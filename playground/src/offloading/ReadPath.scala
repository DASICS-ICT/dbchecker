package offloading

import axi._
import chisel3._
import chisel3.util._

class ReadContext extends Bundle {
  val request = new Request
  val lo = UInt(16.W)
  val hi = UInt(16.W)
}

class DescriptorBeat extends Bundle {
  val word = UInt(128.W)
  val row = UInt(10.W)
  val last = Bool()
  val resp = UInt(2.W)
}

/** Data reads can overlap earlier returns. A ring read owns the R stream
  * until the tagged last beat is consumed, so one grant writer suffices.
  */
class ReadPath(top: Offloading) {
  import top.{ctrl, table, upstream, downstream, wr}
  val free :: bounds :: decode :: slots :: check :: lookup :: decide :: issue :: collect :: finish :: reject :: Nil = Enum(11)
  val state = RegInit(free)
  val req = Reg(new Request)
  val ring = new RingAccess(req, ctrl.rings, write = false)
  val fault = WireDefault(0.U.asTypeOf(new Fault))
  val deny = WireDefault(false.B)
  val failed = top.stopping
  val inflight = RegInit(0.U(4.W))
  val context = Module(new Queue(new ReadContext, 8))
  val returns = Module(new Queue(new AxiReadData(128, 5), 2, pipe = true))
  val runningId = Reg(UInt(5.W))
  val low = Reg(UInt(16.W))
  val high = Reg(UInt(16.W))
  val firstEnd = Reg(UInt(49.W))
  val lastStart = Reg(UInt(49.W))
  val row = RegNext(req.row)
  val tx = table.windows(1)
  val hit = tx.contains(row(8, 0))
  val pendingDD = wr.blocksRead(row(8, 0))
  val window = table.windows(ring.tx)
  val push = WireDefault(false.B)
  val queue = Mux(ctrl.rings(0).tx, ctrl.rings(0), ctrl.rings(1))
  val access = table.data(1)
  val q = table.lookup(1)
  val room = inflight < 8.U && (!inflight.orR || req.a.id === runningId)
  q.valid := state === check && req.admitted && !failed && ring.burst && !ring.hit && req.tagged(queue, false) && hit && !pendingDD && room
  q.bits := row(8, 0)
  val cursor = RegInit(0.U(8.W))
  val idle = state === free && !inflight.orR && !context.io.deq.valid
  upstream.ar.ready := state === free && !ctrl.busy
  when(upstream.ar.fire) {
    req.a := upstream.ar.bits
    req.admitted := ctrl.running
    req.source := top.source(upstream.ar.bits.id)
    state := bounds
    cursor := 0.U
  }
  when(state === bounds) { state := decode }
  when(state === decode) { state := slots }
  when(state === slots) { state := check }
  when(state === check) {
    when(!req.admitted || failed) {
      state := reject
    }.elsewhen(ring.hit && (!ring.burst || !ring.valid)) {
      fault.record(4.U, req.addr, ring.group, ring.slot)
      state := reject
    }.elsewhen(ring.hit) {
      when(room) {
        when(ring.slot =/= window.tail || window.used +& ring.count > ring.q.size(13, 4)) {
          fault.record(3.U, req.addr, ring.group, ring.slot)
          state := reject
        }.otherwise { state := issue }
      }
    }.elsewhen(!ring.burst || !req.tagged(queue, false) || !hit) {
      deny := true.B
      state := reject
    }.elsewhen(!pendingDD && room) { state := lookup }
  }
  when(state === lookup) {
    firstEnd := req.aligned +& req.bytes
    lastStart := ring.end - req.bytes
    state := decide
  }
  when(state === decide) {
    when(failed) { state := reject }
      .elsewhen(!hit || !access.permitsRead(req.addr, firstEnd, lastStart)) {
        deny := true.B
        state := reject
      }.elsewhen(pendingDD) { state := check }
      .otherwise {
        // Reserve before ARVALID. An unaccepted AR is already irrevocable.
        push := true.B
        runningId := req.a.id
        // Every beat intersects this contiguous mapping. Only the first
        // and last beat can have bytes outside it, even for narrow ARs.
        low := VecInit((0 until 16).map(i =>
          access.base <= req.addr || i.U >= access.base(3, 0))).asUInt
        high := VecInit((0 until 16).map(i =>
          access.end >= ring.end || i.U < access.end(3, 0))).asUInt
        state := issue
      }
  }
  downstream.ar.valid := state === issue && (ring.hit || context.io.enq.ready)
  downstream.ar.bits := req.a
  downstream.ar.bits.addr := req.addr
  context.io.enq.valid := downstream.ar.fire && !ring.hit
  context.io.enq.bits.request := req
  context.io.enq.bits.lo := low
  context.io.enq.bits.hi := high
  when(downstream.ar.fire) {
    state := Mux(ring.hit, collect, free)
  }

  // Same-ID data responses precede the one pending ring response.
  // Reserve room for all committed slots and every pipeline stage.
  val credits = 5
  val pending = RegInit(0.U(3.W))
  val r = downstream.r.bits
  val data = context.io.deq
  val ctx = data.bits
  val burst = Mux(data.valid, ctx.request, req)
  val beat = RegInit(0.U(8.W))
  val offset = burst.aligned(3, 0) +& (beat << burst.a.size)
  val last = beat === burst.a.len
  val error = RegInit(0.U(2.W))
  val resp = Mux(error.orR, error, r.resp)
  downstream.r.ready := Mux(data.valid, returns.io.enq.ready, state === collect && pending < credits.U)
  val accept = downstream.r.fire
  data.ready := accept && last
  when(accept) {
    assert(r.id === burst.a.id && r.last === last, "memory R contract")
    error := Mux(last, 0.U, resp)
    beat := Mux(last, 0.U, beat + 1.U)
    when(data.valid && resp.orR && !error.orR) { fault.record(5.U, burst.addr) }
    when(!data.valid && last) { state := finish }
  }

  // The first and last grant bytes may lie inside a full-width PCIe beat.
  val lanes = burst.lanes(offset, beat === 0.U)
  val allowed = Mux(beat === 0.U, ctx.lo, "hffff".U) & Mux(last, ctx.hi, "hffff".U)
  val out = returns.io.enq
  out.valid := data.valid && accept
  out.bits.id := burst.a.id
  out.bits.data := Mux(resp.orR, 0.U, r.data & FillInterleaved(8, lanes & allowed))
  out.bits.resp := resp
  out.bits.last := last
  out.bits.user := 0.U

  // Gather a complete descriptor. Full-width R beats enter every cycle.
  val partial = RegInit(0.U(128.W))
  val assembled = partial | (r.data & FillInterleaved(8, lanes))
  val endSlot = (offset(3, 0) +& burst.bytes) === 16.U
  val descBeat = accept && !data.valid
  when(descBeat) { partial := Mux(endSlot, 0.U, assembled) }
  val incoming = Wire(new DescriptorBeat)
  incoming.word := assembled
  incoming.row := ring.first + offset(8, 4)
  incoming.resp := resp
  incoming.last := last
  val captured = RegEnable(incoming, descBeat && endSlot)
  val captureValid = RegNext(descBeat && endSlot, false.B)
  val candidate = Wire(new Metadata)
  candidate.base := captured.word(63, 0)
  candidate.length := Descriptor.length(captured.word, captured.row(9))
  candidate.read := captured.row(9)
  candidate.write := !captured.row(9)
  candidate.reserved := 0.U

  val parsed = RegNext(captured)
  val meta = RegNext(candidate)
  val format = RegNext(Descriptor.valid(captured.word, captured.row(9)))
  val limit = RegNext(candidate.end)
  val parseValid = RegNext(captureValid, false.B)
  val conflict = ctrl.rings.map(_.overlaps(meta.base, limit)).reduce(_ || _)
  val code = RegNext(Mux(parsed.resp.orR, 5.U, Mux(!format, 2.U, Mux(conflict, 6.U, 0.U))))
  val commit = RegNext(parsed)
  val commitValid = RegNext(parseValid, false.B)
  val poison = RegInit(false.B)
  when(downstream.ar.fire && ring.hit) { poison := false.B }
  val bad = poison || failed || code.orR
  table.entry := RegNext(meta)
  table.publish.valid := commitValid && !bad
  table.publish.bits := commit.row
  when(commitValid && bad) {
    poison := true.B
    when(!poison && !failed) {
      val addr = req.addr + ((commit.row - ring.first) << 4)
      fault.record(code, Mux(code === 6.U, table.entry.base, addr), ring.group, commit.row(8, 0))
    }
  }

  // Stop accepting memory R beats when the tagged pipeline is full.
  val tagged = Module(new Queue(new DescriptorBeat, credits))
  tagged.io.enq.valid := commitValid
  tagged.io.enq.bits := commit
  tagged.io.enq.bits.word := Mux(bad, 0.U, Descriptor.inject(commit.word, commit.row))
  tagged.io.enq.bits.resp := Mux(commit.resp.orR, commit.resp, Mux(bad, 2.U, 0.U))
  when(commitValid) { assert(tagged.io.enq.ready) }

  val d = tagged.io.deq
  val slice = RegInit(0.U(4.W))
  val endSlice = (slice +& req.bytes) === 16.U
  val finalSlice = endSlice && d.bits.last
  val descOut = !inflight.orR && (state === collect || state === finish)
  val local = state === reject && !inflight.orR
  val result = returns.io.deq
  upstream.r.valid := result.valid || local || (descOut && d.valid && (!finalSlice || state === finish))
  upstream.r.bits := result.bits
  result.ready := upstream.r.ready
  val pop = result.fire && result.bits.last
  when(push =/= pop) { inflight := Mux(push, inflight + 1.U, inflight - 1.U) }
  val reserve = descBeat && endSlot
  when(reserve =/= d.fire) { pending := Mux(reserve, pending + 1.U, pending - 1.U) }
  assert(pending <= credits.U && inflight <= 8.U)
  when(descOut || local) {
    upstream.r.bits.id := req.a.id
    upstream.r.bits.resp := Mux(local, 2.U, d.bits.resp)
    upstream.r.bits.data := Mux(local, 0.U, d.bits.word & FillInterleaved(8, req.lanes(slice, false.B)))
    upstream.r.bits.last := Mux(local, cursor === req.a.len, finalSlice)
  }
  d.ready := descOut && upstream.r.fire && endSlice
  when(descOut && upstream.r.fire) { slice := slice + req.bytes }
  when(local && upstream.r.fire) { cursor := cursor + 1.U }
  when((descOut || local) && upstream.r.fire && upstream.r.bits.last) { state := free }
}
