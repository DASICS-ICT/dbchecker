package offloading

import axi._
import chisel3._
import chisel3.util._

class WriteResponse extends Bundle {
  val id = UInt(5.W)
  val address = UInt(48.W)
  val rxData = Bool()
  val local = Bool()
  val invalid = Bool()
}

class CapturedWrite extends Bundle {
  val beat = new AxiWriteData(128)
  val running = Bool()
}

class WriteOutput extends Bundle {
  val beat = new AxiWriteData(128)
  val split = Bool()
  val size = UInt(3.W)
}

/** Admit overlapping RX writes at AW and clip byte enables on W.
  * For ring writes the unit of validation,
  * retirement and forwarding is one complete 16-byte descriptor.
  */
class WritePath(top: Offloading) {
  import top.{ctrl, table, upstream, downstream}
  val capture :: bounds :: decode :: slots :: check :: lookup :: decide :: send :: reject :: Nil = Enum(9)
  val state = RegInit(capture)
  val req = Reg(new Request)
  val ring = new RingAccess(req, ctrl.rings, write = true)
  val txHead = RegInit(0.U(9.W))
  val slot = Reg(UInt(9.W))
  val completion = new Completion(ring, txHead, Mux(state === check, ring.slot, slot))
  when(ctrl.clear) { txHead := 0.U }
  val fault = WireDefault(0.U.asTypeOf(new Fault))
  val deny = WireDefault(false.B)
  val rxPending = RegInit(0.U(4.W))
  val responses = Module(new Queue(new WriteResponse, 8))
  val ack = responses.io.deq
  val record = responses.io.enq
  val runningId = Reg(UInt(5.W))
  val awSent = RegInit(false.B)
  val wDone = RegInit(false.B)
  val started = RegInit(false.B)
  val poison = RegInit(false.B)
  val cursor = RegInit(0.U(8.W))
  val offset = Reg(UInt(4.W))
  val partial = RegInit(0.U(128.W))
  val incomplete = RegInit(false.B)

  // W may precede AW. A single skid beat suffices with AXI backpressure.
  val words = Module(new Queue(new CapturedWrite, 1, pipe = true))
  val data = words.io.deq
  words.io.enq.valid := upstream.w.valid && !ctrl.busy
  words.io.enq.bits.beat := upstream.w.bits
  words.io.enq.bits.running := ctrl.running
  upstream.w.ready := words.io.enq.ready && !ctrl.busy
  upstream.aw.ready := state === capture && !ctrl.busy
  // While decoding an untagged AW, interlock only its own ring.
  val header = Mux(upstream.aw.fire, upstream.aw.bits.addr, req.a.addr)
  val decoding = upstream.aw.fire || state === bounds || state === decode || state === slots
  val candidate = ctrl.rings.map(q => q.enabled && q.base <= header && header < q.end)
  def classifying(tx: Bool): Bool = decoding && ctrl.rings.indices.map { i =>
    candidate(i) && ctrl.rings(i).tx === tx
  }.reduce(_ || _)
  val ddPending = ring.hit && (state === check || (state === send && !wDone && !poison))

  when(upstream.aw.fire) {
    req.a := upstream.aw.bits
    req.source := top.source(upstream.aw.bits.id)
    req.admitted := ctrl.running || (data.valid && data.bits.running)
    state := bounds
    cursor := 0.U
    partial := 0.U
    incomplete := false.B
    awSent := false.B
    wDone := false.B
    started := false.B
    poison := false.B
  }
  when(state === bounds) { state := decode }
  when(state === decode) { state := slots }
  when(state === slots) { state := check }

  val rx = Mux(ctrl.rings(0).kind === 1.U, ctrl.rings(0), ctrl.rings(1))
  val q = table.lookup(0)
  q.valid := false.B
  q.bits := req.row(8, 0)
  val sameId = !ack.valid || runningId === req.a.id
  when(state === check) {
    offset := req.aligned(3, 0)
    slot := ring.slot
    when(!req.admitted || top.stopping) { state := reject }
      .elsewhen(ring.hit && (!ring.burst || !ring.valid)) {
        fault.record(4.U, req.addr, ring.group)
        state := reject
      }.elsewhen(sameId && record.ready) {
        when(ring.hit) {
          // Preserve RX packet-before-descriptor order across addresses.
          when(ring.tx || !rxPending.orR) { state := send }
        }.elsewhen(!ring.burst || !req.tagged(rx, true) || !table.active(req.row)) {
          deny := true.B
          state := reject
        }.otherwise {
          q.valid := true.B
          state := lookup
        }
      }
  }
  // Every admitted INCR stays within one 4 KiB page. Saturate each
  // boundary to that page before dropping the high address bits.
  val access = table.data(0)
  val line = Reg(UInt(8.W))
  val lower = Reg(UInt(12.W))
  val upper = Reg(UInt(12.W))
  when(state === lookup) { state := decide }
  when(state === decide) {
    when(top.stopping) { state := reject }
      .elsewhen(!table.active(req.row) || !access.permitsWrite(req.addr, ring.end)) {
        deny := true.B
        state := reject
      }.otherwise {
        line := req.addr(11, 4)
        lower := Mux(access.base <= req.addr, 0.U, access.base(11, 0))
        upper := Mux(access.end >= ring.end, "hfff".U, (access.end - 1.U)(11, 0))
        state := send
      }
  }

  val beat = data.bits.beat
  val lanes = req.lanes(offset, cursor === 0.U)
  val assembled = partial | (beat.data & FillInterleaved(8, lanes))
  val endSlot = (offset +& req.bytes) === 16.U
  val hasDD = Mux(ring.tx, assembled(96), assembled(64))
  val badRx = !ring.tx && (!assembled(65) || assembled(111, 96) > 2048.U)
  val missing = Mux(ring.tx, (completion.txMask & ~table.active(1023, 512)).orR,
    !table.active(Cat(false.B, slot)))
  val code = Mux(incomplete || beat.strb =/= lanes, 4.U,
    Mux(!hasDD || missing, 3.U, Mux(badRx, 2.U, 0.U)))
  val bad = poison || top.stopping || code.orR

  // After a valid prefix AW is irrevocable. Complete its original length
  // with all byte enables disabled from the first invalid slot onward.
  val output = Module(new Queue(new WriteOutput, 1, pipe = true))
  val put = output.io.enq
  val sending = state === send && !wDone
  val emit = !ring.hit || (endSlot && (started || !bad))
  data.ready := (state === reject && !wDone) || (sending && (!emit || put.ready))
  put.valid := sending && data.valid && emit
  put.bits.size := req.a.size
  put.bits.split := ring.hit && req.a.size =/= 4.U
  put.bits.beat := beat
  // The request can include entirely masked beats on either side.
  // Keep the original length and advance only when accepting a W beat.
  val inRange = VecInit((0 until 16).map { i =>
    val byte = Cat(line, i.U(4.W))
    lower <= byte && byte <= upper
  }).asUInt
  put.bits.beat.strb := beat.strb & lanes & inRange
  when(ring.hit) {
    put.bits.beat.data := Mux(bad, 0.U, assembled)
    put.bits.beat.strb := Mux(bad, 0.U, "hffff".U)
  }
  table.retire := 0.U
  when(data.fire) {
    assert(beat.last === (cursor === req.a.len), "bridge WLAST contract")
    cursor := cursor + 1.U
    offset := offset + req.bytes
    when(endSlot) { line := line + 1.U }
    when(beat.last) { wDone := true.B }
    when(sending && ring.hit) {
      partial := Mux(endSlot, 0.U, assembled)
      incomplete := !endSlot && (incomplete || beat.strb =/= lanes)
      when(endSlot) {
        slot := slot + 1.U
        when(bad) {
          poison := true.B
          when(!poison && !top.stopping) { fault.record(code, req.addr, ring.group, slot) }
          when(!started) { state := reject }
        }.otherwise {
          assert(put.fire)
          started := true.B
          table.retire := completion.mask
          when(ring.tx) { txHead := completion.next }
        }
      }
    }
  }

  // Neither AWVALID nor WVALID depends on the other channel's READY.
  downstream.aw.valid := state === send && (!ring.hit || started) && !awSent
  downstream.aw.bits := req.a
  downstream.aw.bits.addr := req.addr
  when(downstream.aw.fire) { awSent := true.B }
  val out = output.io.deq
  val slice = RegInit(0.U(4.W))
  val width = (1.U(5.W) << out.bits.size)(4, 0)
  val endSlice = !out.bits.split || (slice +& width) === 16.U
  downstream.w.valid := out.valid
  downstream.w.bits := out.bits.beat
  when(out.bits.split) {
    val mask = (((1.U(17.W) << width) - 1.U)(15, 0) << slice)(15, 0)
    downstream.w.bits.strb := out.bits.beat.strb & mask
    downstream.w.bits.data := out.bits.beat.data & FillInterleaved(8, mask)
    downstream.w.bits.last := out.bits.beat.last && endSlice
  }
  out.ready := downstream.w.ready && endSlice
  when(downstream.w.fire) { slice := Mux(endSlice, 0.U, slice + width) }

  // Reserve a response entry before sending. No B can retire a slot.
  val local = state === reject
  record.valid := wDone && (local || awSent || downstream.aw.fire)
  record.bits.id := req.a.id
  record.bits.address := req.addr
  record.bits.rxData := !local && !ring.hit
  record.bits.local := local
  record.bits.invalid := poison
  when(record.fire) {
    when(!local) { runningId := req.a.id }
    state := capture
    wDone := false.B
  }
  val b = downstream.b
  val reply = Module(new Queue(new AxiWriteResp(5), 8))
  b.ready := ack.valid && !ack.bits.local && reply.io.enq.ready
  ack.ready := reply.io.enq.ready && (ack.bits.local || b.valid)
  reply.io.enq.valid := ack.valid && (ack.bits.local || b.valid)
  reply.io.enq.bits.id := ack.bits.id
  reply.io.enq.bits.resp := Mux(ack.bits.local || ack.bits.invalid, 2.U, b.bits.resp)
  reply.io.enq.bits.user := 0.U
  when(b.fire) {
    assert(b.bits.id === ack.bits.id, "memory B contract")
    when(b.bits.resp.orR) { fault.record(5.U, ack.bits.address) }
  }
  val inc = record.fire && record.bits.rxData
  val dec = ack.fire && ack.bits.rxData
  when(inc =/= dec) { rxPending := Mux(inc, rxPending + 1.U, rxPending - 1.U) }
  upstream.b <> reply.io.deq
  val idle = state === capture && !data.valid && !out.valid && !ack.valid && !reply.io.deq.valid
}
