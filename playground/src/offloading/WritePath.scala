package offloading

import axi._
import chisel3._
import chisel3.util._

class WriteCommand extends Bundle {
  val a = new AxiAddr(64, 128, 5)
  val bank = UInt(2.W)
  val dd = Bool()
}

class CapturedWrite extends Bundle {
  val beat = new AxiWriteData(128)
  val running = Bool()
}

/** Validate one W beat per cycle in parallel with replay of previously
  * approved bursts. No AW/W is issued before the final strobe is checked.
  */
class WritePath(top: Offloading) {
  import top.{ctrl, table, upstream, downstream}
  val capture :: bounds :: decode :: slots :: check :: verify :: lookup :: decide :: validateTX :: drain :: enqueue :: waitDD :: reject :: Nil = Enum(13)
  val state = RegInit(capture)
  val req = Reg(new Request)
  val ring = new RingAccess(req, ctrl.rings, write = true)
  val txHead = RegInit(0.U(9.W))
  val completion = new Completion(ring, txHead)
  when(ctrl.clear) { txHead := 0.U }
  val fault = WireDefault(0.U.asTypeOf(new Fault))
  val deny = WireDefault(false.B)
  val rxPending = new Outstanding
  val runningId = Reg(UInt(5.W))

  // AW and W can arrive in either order, including an entire narrow burst.
  val addresses = Module(new Queue(new Request, 8))
  val words = Module(new Queue(new CapturedWrite, 256))
  val addr = addresses.io.deq
  val data = words.io.deq
  addresses.io.enq.valid := upstream.aw.valid
  addresses.io.enq.bits.a := upstream.aw.bits
  addresses.io.enq.bits.source := top.source(upstream.aw.bits.id)
  addresses.io.enq.bits.admitted := ctrl.running
  upstream.aw.ready := addresses.io.enq.ready
  words.io.enq.valid := upstream.w.valid
  words.io.enq.bits.beat := upstream.w.bits
  words.io.enq.bits.running := ctrl.running
  upstream.w.ready := words.io.enq.ready

  val commands = Module(new Queue(new WriteCommand, 4))
  val bank = RegInit(0.U(2.W))
  val fifo = Mem(1024, new AxiWriteData(128))
  val cursor = RegInit(0.U(8.W))
  val offset = Reg(UInt(10.W))
  val row = Reg(UInt(10.W))
  val partial = Reg(UInt(128.W))
  val lo = Reg(UInt(49.W))
  val hi = Reg(UInt(49.W))
  val any = RegInit(false.B)
  val invalid = RegInit(false.B)
  val beat = data.bits.beat
  val last = cursor === req.a.len
  val rx = Mux(ctrl.rings(0).kind === 1.U, ctrl.rings(0), ctrl.rings(1))
  val q = table.lookup(0)
  q.valid := false.B
  q.bits := req.row(8, 0)
  val close = WireDefault(0.U(1024.W))
  table.close := RegNext(close, 0.U)
  table.retire := 0.U

  val paired = (addr.valid || upstream.aw.fire) && (data.valid || upstream.w.fire)
  val classify = (state === capture && paired) || state === bounds || state === decode || state === slots
  val ddPending = ring.hit && (state === check || state === verify ||
    state === validateTX || state === drain)
  addr.ready := state === capture && data.valid && commands.io.enq.ready
  when(addr.fire) {
    req := addr.bits
    // Stopping may separate an already accepted AW from its W or vice versa.
    req.admitted := addr.bits.admitted || data.bits.running
    state := bounds
    cursor := 0.U
    partial := 0.U
    any := false.B
    invalid := false.B
  }
  when(state === bounds) { state := decode }
  when(state === decode) { state := slots }
  when(state === slots) { state := check }
  def bad(code: UInt, slot: UInt): Unit = {
    fault.record(code, req.addr, Mux(ring.hit, ring.group, 65535.U), Mux(ring.hit, slot, 65535.U))
    invalid := true.B
  }
  when(state === check) {
    offset := req.aligned(3, 0)
    row := ring.first
    state := verify
    when(!req.admitted || ctrl.failed) { invalid := true.B }
      .elsewhen(!ring.burst || (ring.hit && !ring.valid)) { bad(4.U, ring.slot) }
  }

  // Use the actual strobed byte range, including unaligned and sparse writes.
  val lanes = req.lanes(offset, cursor === 0.U)
  // Valid bursts cannot cross 4 KiB. Include the carry at the exclusive end.
  val line = Cat(req.addr(47, 12), req.addr(11, 4) + offset(9, 4))
  val firstByte = Cat(line, PriorityEncoder(beat.strb))
  val limit = Cat(line, ~PriorityEncoder(Reverse(beat.strb))) +& 1.U
  val assembled = partial | (beat.data & FillInterleaved(8, lanes))
  val endSlot = (offset(3, 0) +& req.bytes) === 16.U
  val slot = row(8, 0)
  val hasDD = Mux(ring.tx, assembled(96), assembled(64))
  val badRx = !ring.tx && (!assembled(65) || assembled(111, 96) > 2048.U)
  data.ready := state === verify
  when(data.fire) {
    fifo.write(Cat(bank, cursor), beat)
    cursor := cursor + 1.U
    offset := offset + req.bytes
    when(endSlot) { row := row + 1.U }
    partial := Mux(endSlot, 0.U, assembled)
    when(beat.strb.orR) {
      when(!any) { lo := firstByte }
      hi := limit
      any := true.B
    }
    // Keep consuming through WLAST even after an early validation failure.
    when(beat.last) { state := reject }
    when(invalid || ctrl.failed) { invalid := true.B }
      .elsewhen(last =/= beat.last || (beat.strb & ~lanes).orR || (ring.hit && beat.strb =/= lanes)) {
        bad(4.U, slot)
      }.elsewhen(ring.hit && endSlot && (!hasDD || !table.active(row))) {
        bad(3.U, slot)
      }.elsewhen(ring.hit && endSlot && badRx) {
        close := UIntToOH(row, 1024)
        bad(2.U, slot)
      }.elsewhen(last) {
        when(ring.hit && ring.tx) {
          state := validateTX
        }.elsewhen(ring.hit) {
          close := completion.mask
          state := drain
        }.elsewhen(!req.tagged(rx, true) || !table.active(req.row) || !(any || beat.strb.orR)) {
          deny := true.B
        }.otherwise {
          q.valid := true.B
          state := lookup
        }
      }
  }
  when(state === lookup) { state := decide }
  when(state === decide) {
    when(ctrl.failed) { state := reject }
      .elsewhen(!table.active(req.row) || !table.data(0).permitsWrite(lo, hi)) {
        deny := true.B
        state := reject
      }.otherwise { state := enqueue }
  }

  // Include descriptors without RS. Reject holes and a physical DD burst
  // straddling the head (it would include rows outside the inferred range).
  val missing = (completion.txMask & ~table.active(1023, 512)).orR
  when(state === validateTX) {
    when(ctrl.failed) { state := reject }
      .elsewhen(missing || !completion.contains(ring.first)) {
        bad(3.U, completion.last)
        state := reject
      }.otherwise {
        close := completion.mask
        state := drain
      }
  }

  val waitData = top.tx.intersects(completion) || rxPending.intersects(completion)
  when(state === drain) {
    when(ctrl.failed) { state := reject }
      .elsewhen(!waitData) { state := enqueue }
  }
  // Preserve AXI IDs. A change of ID fences older responses to keep the
  // completion FIFO ordered. DD holds its slot mask through downstream B.
  val admit = commands.io.enq
  val room = !rxPending.full && (rxPending.empty || runningId === req.a.id)
  admit.valid := state === enqueue && room && !ctrl.failed
  admit.bits.a := req.a
  admit.bits.a.addr := req.addr
  admit.bits.dd := ring.hit
  admit.bits.bank := bank
  when(state === enqueue && ctrl.failed) { state := reject }
  when(admit.fire) {
    bank := bank + 1.U
    runningId := req.a.id
    when(ring.hit) {
      assert(!waitData && (table.closing & completion.mask) === completion.mask)
      state := waitDD
    }.otherwise {
      rxPending.push := true.B
      rxPending.row := req.row
      state := capture
    }
  }

  val cmd = commands.io.deq
  val sent = RegInit(0.U(8.W))
  val awSent = RegInit(false.B)
  val wSent = RegInit(false.B)
  val responses = Module(new Queue(new WriteCommand, 8))
  val sending = cmd.valid && responses.io.enq.ready
  downstream.aw.valid := sending && !awSent
  downstream.aw.bits := cmd.bits.a
  downstream.w.valid := sending && !wSent
  downstream.w.bits := fifo(Cat(cmd.bits.bank, sent))
  when(downstream.aw.fire) { awSent := true.B }
  when(downstream.w.fire) {
    when(downstream.w.bits.last) { wSent := true.B }
      .otherwise { sent := sent + 1.U }
  }
  cmd.ready := responses.io.enq.ready && (awSent || downstream.aw.fire) &&
    (wSent || (downstream.w.fire && downstream.w.bits.last))
  responses.io.enq.valid := cmd.fire
  responses.io.enq.bits := cmd.bits
  when(cmd.fire) {
    sent := 0.U
    awSent := false.B
    wSent := false.B
  }

  val ack = responses.io.deq
  val b = downstream.b
  val badB = b.bits.resp.orR || b.bits.id =/= ack.bits.a.id
  val reply = Module(new Queue(new AxiWriteResp(5), 8))
  val local = state === reject && rxPending.empty
  b.ready := ack.valid && reply.io.enq.ready
  ack.ready := b.fire
  reply.io.enq.valid := b.fire || local
  reply.io.enq.bits.id := Mux(local, req.a.id, ack.bits.a.id)
  reply.io.enq.bits.resp := Mux(local || (badB && !b.bits.resp(1)), 2.U, b.bits.resp)
  reply.io.enq.bits.user := 0.U
  when(local && reply.io.enq.fire) { state := capture }
  when(b.fire) {
    when(badB) {
      fault.record(5.U, ack.bits.a.addr, Mux(ack.bits.dd, ring.group, 65535.U),
        Mux(ack.bits.dd, ring.slot, 65535.U))
    }
    when(ack.bits.dd) {
      assert(state === waitDD)
      when(!badB) {
        table.retire := completion.mask
        when(ring.tx) { txHead := completion.next }
      }
      state := capture
    }.otherwise { rxPending.pop := true.B }
  }
  upstream.b <> reply.io.deq
  val idle = state === capture && !addr.valid && !data.valid && rxPending.empty && !reply.io.deq.valid
}
