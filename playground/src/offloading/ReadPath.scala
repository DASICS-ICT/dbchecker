package offloading

import chisel3._
import chisel3.util._

/** One read transaction. Buffer the whole burst so a late RRESP error cannot
  * expose part of a descriptor. Narrow transfers share the same 16-byte row.
  */
class ReadPath(top: Offloading) {
  import top.{ctrl, table, upstream, downstream, wr}
  val free :: bounds :: decode :: slots :: mask :: check :: lookup :: decide :: issue :: collect :: grant :: respond :: Nil = Enum(12)
  val state = RegInit(free)
  val req = Reg(new Request)
  val ring = new RingAccess(req, ctrl.rings)
  val idle = state === free
  val fault = WireDefault(0.U.asTypeOf(new Fault))
  val deny = WireDefault(false.B)
  val txOutstanding = RegInit(false.B)
  val cursor = RegInit(0.U(8.W))
  val offset = Reg(UInt(10.W))
  val beatRow = offset(9, 4)
  val buffer = Reg(Vec(33, Vec(16, UInt(8.W))))
  val response = RegInit(0.U(2.W))
  val stale = RegInit(false.B)
  val firstEnd = Reg(UInt(49.W))
  val lastStart = Reg(UInt(49.W))
  val grantLo = Reg(UInt(48.W))
  val grantHi = Reg(UInt(49.W))
  // Both slot ranges have settled before a write reaches its final beat.
  val closingNow = wr.closing && RegNext(wr.ring.intersects(ring))
  val retiring = (table.closing & ring.mask).orR || closingNow
  val tx = Mux(ctrl.rings(0).tx, ctrl.rings(0), ctrl.rings(1))
  // The request is stable throughout decode, lookup and admission.
  val row = RegNext(req.row)
  val hit = table.active(row) && !table.close(row)
  val validAtLookup = RegEnable(hit, state === check)
  val access = table.data(1)
  val pendingDD = wr.classify || (wr.ddPending && wr.ring.contains(row))
  val q = table.lookup(1)
  q.valid := state === check && !ring.hit && req.tagged(tx, false) && hit && !pendingDD
  q.bits := req.row(8, 0)

  upstream.ar.ready := idle
  when(upstream.ar.fire) {
    req.a := upstream.ar.bits
    req.admitted := ctrl.running
    req.source := top.source(upstream.ar.bits.id)
    state := bounds
    cursor := 0.U
    response := 0.U
    stale := false.B
  }
  def reject(resp: UInt = 2.U): Unit = {
    response := resp
    cursor := 0.U
    state := respond
  }
  def bad(code: UInt, slot: UInt, addr: UInt): Unit = {
    fault.record(code, addr, Mux(ring.hit, ring.group, 65535.U), Mux(ring.hit, slot, 65535.U))
    reject()
  }
  when(state === bounds) { state := decode }
  when(state === decode) { state := slots }
  when(state === slots) { state := mask }
  when(state === mask) {
    offset := req.aligned(3, 0)
    state := check
  }
  when(state === check) {
    when(!req.admitted || ctrl.failed || top.writeError) {
      reject()
    }.elsewhen(!ring.burst || (ring.hit && !ring.valid)) {
      bad(4.U, ring.slot, req.addr)
    }.elsewhen(ring.hit) {
      when(!retiring && !wr.classify && !(wr.ddPending && wr.ring.intersects(ring))) { state := issue }
    }.elsewhen(!req.tagged(tx, false) || !hit) {
      deny := true.B
      reject()
    }.elsewhen(!pendingDD) { state := lookup }
  }
  when(state === lookup) {
    firstEnd := req.aligned +& req.bytes
    lastStart := ring.end - req.bytes
    state := decide
  }
  when(state === decide) {
    when(ctrl.failed || top.writeError) {
      reject()
    }.elsewhen(!validAtLookup || !hit || !access.coversBeats(req.addr, firstEnd, lastStart)) {
      deny := true.B
      reject()
    }.elsewhen(pendingDD) {
      state := check
    }.otherwise {
      // There can be no concurrent grant writer during this read. Live rows
      // are immutable, and a same-cycle close always wins over admission.
      grantLo := access.base(47, 0)
      grantHi := access.end(48, 0)
      txOutstanding := true.B
      state := issue
    }
  }
  downstream.ar.valid := state === issue
  downstream.ar.bits := req.a
  downstream.ar.bits.addr := req.addr
  when(downstream.ar.fire) {
    state := collect
    assert(ring.hit || txOutstanding)
  }
  // A DD invalidates a reread even if B has already retired by RLAST.
  when((state === issue || state === collect || state === grant) && closingNow) {
    stale := true.B
  }
  downstream.r.ready := state === collect
  val r = downstream.r.bits
  val last = cursor === req.a.len
  val malformed = r.id =/= req.a.id || r.last =/= last
  val lanes = req.lanes(offset, cursor === 0.U)
  val lineRow = req.addr(47, 4) +& beatRow
  val loRow = Cat(0.U(1.W), grantLo(47, 4))
  val hiRow = grantHi(48, 4)
  val grantMask = VecInit((0 until 16).map { i =>
    val aboveLo = lineRow > loRow || (lineRow === loRow && i.U >= grantLo(3, 0))
    val belowHi = lineRow < hiRow || (lineRow === hiRow && i.U < grantHi(3, 0))
    aboveLo && belowHi
  }).asUInt
  val dataLanes = Mux(ring.hit, lanes, lanes & grantMask)
  table.begin := false.B
  table.first := ring.first
  table.count := ring.count
  table.stale := stale || closingNow
  table.word := buffer(table.cursor.pad(6)).asUInt
  // The candidate is loaded at fetch, then compared after decode.
  table.ringConflict := RegNext(ctrl.rings.map(
    _.overlaps(table.candidate.base, table.candidate.end)).reduce(_ || _))
  when(downstream.r.fire) {
    for (i <- 0 until 16) {
      when(dataLanes(i) && !response.orR) { buffer(beatRow)(i) := r.data(8*i+7, 8*i) }
    }
    val err = Mux(response.orR, response, Mux(r.resp(1), r.resp, 2.U))
    when(malformed || response.orR || r.resp.orR) {
      when(!response.orR) {
        fault.record(5.U, req.addr, Mux(ring.hit, ring.group, 65535.U),
          Mux(ring.hit, ring.slot, 65535.U))
      }
      response := err
    }
    offset := offset + req.bytes
    when(r.last) {
      offset := req.aligned(3, 0)
      cursor := 0.U
      when(malformed || response.orR || r.resp.orR) {
        reject(err)
      }.elsewhen(ring.hit) {
        when(ctrl.failed || top.writeError) { reject() }
          .otherwise { table.begin := true.B; state := grant }
      }.otherwise {
        state := respond
      }
    }.elsewhen(!last) { cursor := cursor + 1.U }
  }
  when(state === grant && table.done) {
    when(table.error.orR) {
      val here = ring.slot + table.cursor
      bad(table.error, here, req.addr + (table.cursor << 4))
      when(table.error === 6.U) { fault.address := table.candidate.base }
    }.elsewhen(ctrl.failed || top.writeError) {
      reject()
    }.otherwise { state := respond }
  }
  val raw = buffer(beatRow).asUInt
  val injected = Descriptor.inject(raw, ring.first + beatRow)
  val result = Mux(ring.hit, injected, raw)
  upstream.r.valid := state === respond
  upstream.r.bits.id := req.a.id
  upstream.r.bits.resp := response
  upstream.r.bits.last := last
  upstream.r.bits.data := Mux(response.orR, 0.U, result & FillInterleaved(8, dataLanes))
  when(upstream.r.fire) {
    offset := offset + req.bytes
    when(last) {
      state := free
      txOutstanding := false.B
    }.otherwise { cursor := cursor + 1.U }
  }
}
