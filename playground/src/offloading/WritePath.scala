package offloading

import axi._
import chisel3._
import chisel3.util._

/** Capture W independently of AW. Before AW the transfer width is unknown, so
  * the raw FIFO covers 256 narrow beats. Accepted payload is capped at 512 B.
  */
class WritePath(top: Offloading) {
  import top.{ctrl, table, upstream, downstream}
  val capture :: bounds :: decode :: slots :: check :: prepare :: verify :: lookup :: decide :: drain :: send :: waitB :: reply :: Nil = Enum(13)
  val state = RegInit(capture)
  val req = Reg(new Request)
  val ring = new RingAccess(req, ctrl.rings)
  val haveA = RegInit(false.B)
  val haveW = RegInit(false.B)
  val words = RegInit(0.U(9.W))
  val idle = state === capture && !haveA && !words.orR
  val fault = WireDefault(0.U.asTypeOf(new Fault))
  val deny = WireDefault(false.B)
  val response = RegInit(0.U(2.W))
  val fifo = Mem(256, new AxiWriteData(128))
  val cursor = RegInit(0.U(8.W))
  val raw = fifo(cursor)
  val beat = RegEnable(raw, state === prepare)
  val last = req.a.len === cursor
  val offset = Reg(UInt(10.W))
  val lanes = Reg(UInt(16.W))
  lanes := req.lanes(offset, cursor === 0.U)
  val lo = Reg(UInt(49.W))
  val hi = Reg(UInt(49.W))
  val any = RegInit(false.B)
  val partial = Reg(UInt(128.W))
  val awSent = RegInit(false.B)
  val wSent = RegInit(false.B)
  val rx = Mux(ctrl.rings(0).kind === 1.U, ctrl.rings(0), ctrl.rings(1))
  val q = table.lookup(0)
  q.valid := false.B
  q.bits := req.row(8, 0)
  val close = WireDefault(0.U(1024.W))
  table.close := RegNext(close, 0.U)
  table.retire := 0.U
  upstream.aw.ready := state === capture && !haveA
  upstream.w.ready := state === capture && !haveW
  when(upstream.aw.fire) {
    req.a := upstream.aw.bits
    req.source := top.source(upstream.aw.bits.id)
    haveA := true.B
  }
  when(upstream.w.fire) {
    when(words < 256.U) {
      fifo.write(words(7, 0), upstream.w.bits)
      words := words + 1.U
    }.otherwise { words := 257.U }
    haveW := upstream.w.bits.last
  }
  when(idle && (upstream.aw.fire || upstream.w.fire)) {
    req.admitted := ctrl.running
  }
  when(state === capture && haveA && haveW) {
    state := bounds
    cursor := 0.U
    response := 0.U
    partial := 0.U
    any := false.B
    awSent := false.B
    wSent := false.B
  }
  when(state === bounds) { state := decode }
  when(state === decode) { state := slots }
  when(state === slots) { state := check }
  val paired = (haveA || upstream.aw.fire) && (haveW || (upstream.w.fire && upstream.w.bits.last))
  val classify = (paired && state === capture) || state === bounds ||
    state === decode || state === slots
  val ddPending = ring.hit && (state === check || state === prepare || state === verify)
  val closing = RegNext(state === verify && last && ring.hit, false.B)
  def reject(): Unit = {
    response := 2.U
    state := reply
  }
  def bad(code: UInt, slot: UInt): Unit = {
    fault.record(code, req.addr, Mux(ring.hit, ring.group, 65535.U), Mux(ring.hit, slot, 65535.U))
    reject()
  }
  when(state === check) {
    when(!req.admitted || ctrl.failed) { reject() }
      .elsewhen(words =/= req.beats || !ring.burst || (ring.hit && !ring.valid)) {
        bad(4.U, ring.slot)
      }.otherwise {
        offset := req.aligned(3, 0)
        state := prepare
      }
  }

  // Aggregate actual strobed byte bounds, including narrow and unaligned INCR.
  when(state === prepare) { state := verify }
  val line = RegNext(Cat(req.addr(47, 4), 0.U(4.W)) +& (offset & ~15.U(10.W)))
  val firstByte = line + PriorityEncoder(beat.strb)
  val limit = line + (16.U(5.W) - PriorityEncoder(Reverse(beat.strb)))
  val nextLo = Mux(any, lo, firstByte)
  val nextHi = Mux(beat.strb.orR, limit, hi)
  val assembled = partial | (beat.data & FillInterleaved(8, lanes))
  val endSlot = (offset(3, 0) +& req.bytes) === 16.U
  val slot = RegNext(ring.slot + offset(8, 4))
  val row = Cat(ring.tx, slot)
  val slotActive = RegNext(table.active(Cat(ring.tx, ring.slot + offset(8, 4))))
  val hasDD = Mux(ring.tx, assembled(96), assembled(64))
  val badRx = !ring.tx && (!assembled(65) || assembled(111, 96) > 2048.U)
  when(state === verify) {
    state := prepare
    offset := offset + req.bytes
    cursor := cursor + 1.U
    when(beat.strb.orR) {
      lo := nextLo
      hi := nextHi
      any := true.B
    }
    partial := Mux(endSlot, 0.U, assembled)
    when(ctrl.failed) { reject() }
      .elsewhen((beat.strb & ~lanes).orR || (ring.hit && beat.strb =/= lanes)) {
        bad(4.U, slot)
      }.elsewhen(ring.hit && endSlot && (!hasDD || !slotActive)) {
        bad(3.U, slot)
      }.elsewhen(ring.hit && endSlot && badRx) {
        close := UIntToOH(row, 1024)
        bad(2.U, slot)
      }.elsewhen(last) {
        cursor := 0.U
        when(ring.hit) {
          close := ring.mask
          state := drain
        }.elsewhen(!req.tagged(rx, true) || !table.active(req.row) || !(any || beat.strb.orR)) {
          deny := true.B
          reject()
        }.otherwise {
          q.valid := true.B
          state := lookup
        }
      }
  }
  when(state === lookup) { state := decide }
  when(state === decide) {
    when(ctrl.failed) { reject() }
      .elsewhen(!table.active(req.row) || !table.data(0).covers(lo, hi)) {
        deny := true.B
        reject()
      }.otherwise { state := send }
  }
  // RX writes and DD share the one write context. TX reads have a separate
  // context and are outstanding until their final upstream R handshake.
  val waitRead = top.txBusy && ring.contains(top.txRow)
  when(state === drain) {
    when(ctrl.failed) { reject() }
      .elsewhen(!waitRead) { state := send }
  }
  downstream.aw.bits := req.a
  downstream.aw.bits.addr := req.addr
  downstream.aw.valid := state === send && !awSent
  downstream.w.bits := raw
  downstream.w.valid := state === send && !wSent
  when(state === send) {
    when(ring.hit) {
      assert(!waitRead && !(table.active & ring.mask).orR)
      assert((table.closing & ring.mask) === ring.mask)
    }
    when(downstream.aw.fire) { awSent := true.B }
    when(downstream.w.fire) {
      when(last) { wSent := true.B }.otherwise { cursor := cursor + 1.U }
    }
    when((awSent || downstream.aw.fire) && (wSent || (downstream.w.fire && last))) {
      state := waitB
    }
  }
  downstream.b.ready := state === waitB
  when(downstream.b.fire) {
    val b = downstream.b.bits
    when(b.resp.orR || b.id =/= req.a.id) {
      bad(5.U, ring.slot)
      response := Mux(b.resp(1), b.resp, 2.U)
    }.elsewhen(ring.hit) { table.retire := ring.mask }
    state := reply
  }
  upstream.b.valid := state === reply
  upstream.b.bits.id := req.a.id
  upstream.b.bits.resp := response
  when(upstream.b.fire) {
    haveA := false.B
    haveW := false.B
    words := 0.U
    state := capture
  }
}
