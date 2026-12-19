package offloading

import axi._
import chisel3._
import chisel3.util._

/** Single platform clock. AW and W can arrive independently in either order. */
class Control extends Module {
  val bus = IO(new AxiLiteSlave(32, 32))
  val rings = IO(Output(Vec(2, new RingConfig)))
  val fault = IO(Input(new Fault))
  val denied = IO(Input(UInt(2.W)))
  val idle = IO(Input(Bool()))
  val busy = IO(Output(Bool()))
  val running = IO(Output(Bool()))
  val failed = IO(Output(Bool()))
  val clear = IO(Output(Bool()))
  val status = IO(Output(UInt(3.W)))

  // Lab build only. CMD=1 always starts the full checker. A separate
  // privileged START is accepted only with a quiescent interface in IDLE.
  val direct = IO(Output(Bool()))
  val activity = IO(Input(UInt(7.W)))
  val selected = RegInit(false.B)
  val bypass = RegInit(false.B)
  val seen = RegInit(0.U(7.W))
  direct := bypass
  seen := seen | activity

  val sIdle :: sRun :: sDrain :: sHalted :: sFault :: sBusy :: Nil = Enum(6)
  val state = RegInit(sIdle)
  val error = RegInit(0.U.asTypeOf(new Fault))
  val count = RegInit(0.U(32.W))
  val regs = RegInit(0.U.asTypeOf(Vec(2, new RingConfig)))
  rings := regs
  running := state === sRun
  busy := state === sBusy
  // STOP must not re-enable pending lookups while draining a fault.
  failed := error.code.orR
  status := state
  clear := state === sBusy || (state === sDrain && idle)

  def buffer[T <: Data](port: DecoupledIO[T], consume: Bool): T = {
    val saved = Reg(chiselTypeOf(port.bits))
    val full = RegInit(false.B)
    port.ready := !full
    when(port.fire) { saved := port.bits; full := true.B }
    when(consume) { full := false.B }
    saved
  }
  val bValid = RegInit(false.B)
  val bResp = Reg(UInt(2.W))
  val issue = Wire(Bool())
  val addr = buffer(bus.aw, issue).addr
  val w = buffer(bus.w, issue)
  issue := !bus.aw.ready && !bus.w.ready && !bValid
  bus.b.valid := bValid
  bus.b.bits.resp := bResp
  when(bus.b.fire) { bValid := false.B }

  // Support local offsets and the MPSoC aperture. Never alias higher offsets.
  def mapped(a: UInt): Bool = a(31, 12) === 0.U || a(31, 12) === "h81000".U
  val rValid = RegInit(false.B)
  val read = Reg(new AxiLiteReadData(32))
  val ra = bus.ar.bits.addr
  // A denial reaches the counter one cycle after the data decision.
  // A concurrent counter read must observe that increment.
  bus.ar.ready := !rValid && !denied.orR
  bus.r.valid := rValid
  bus.r.bits := read
  when(bus.r.fire) { rValid := false.B }
  val rd = WireDefault(0.U(32.W))
  val readable = WireDefault(false.B)
  val writable = WireDefault(false.B)
  def field(offset: Int, value: UInt)(store: UInt => Unit): Unit = {
    when(ra(11, 0) === offset.U) { rd := value; readable := true.B }
    when(addr(11, 0) === offset.U && state === sIdle) {
      writable := true.B
      when(issue && mapped(addr) && w.strb.andR) { store(w.data) }
    }
  }
  for (i <- 0 until 2) {
    val q = regs(i)
    val base = 0x100 + 32 * i
    field(base, q.device)(q.device := _)
    field(base + 4, q.base(31, 0))(v => q.base := Cat(q.base(63, 32), v))
    field(base + 8, q.base(63, 32))(v => q.base := Cat(v, q.base(31, 0)))
    field(base + 12, q.size)(q.size := _)
    field(base + 16, q.kind)(q.kind := _)
    field(base + 20, q.capacity)(q.capacity := _)
  }
  for ((v, i) <- Seq(state, error.code, Cat(error.group, error.slot),
                      error.address(31, 0), error.address(63, 32), count).zipWithIndex) {
    when(ra(11, 0) === (4 + 4*i).U) { rd := v; readable := true.B }
  }
  when(ra(11, 0) === 0x20.U) {
    rd := Cat("h414200".U(24.W), seen, bypass)
    readable := true.B
  }
  when(bus.ar.fire) {
    rValid := true.B
    val ok = mapped(ra) && readable
    read.data := Mux(ok, rd, 0.U)
    read.resp := Mux(ok, 0.U, 2.U)
  }
  val sum = count +& denied
  count := Mux(sum(32), "hffffffff".U, sum(31, 0))
  when(issue) {
    val cmd = addr(11, 0) === 0.U
    val nativeStart = w.data === "h41420001".U
    val start = (w.data === 1.U || nativeStart) && state === sIdle && idle
    val stop = w.data === 2.U && (state === sRun || state === sFault)
    val resetCmd = w.data === 4.U && state === sHalted
    val ok = mapped(addr) && w.strb.andR && (writable || (cmd && (start || stop || resetCmd)))
    bValid := true.B
    bResp := Mux(ok, 0.U, 2.U)
    when(ok && cmd) {
      when(start) { state := sBusy; selected := nativeStart }
      when(stop) { state := sDrain }
      when(resetCmd) {
        state := sIdle
        selected := false.B
        seen := 0.U
        regs := 0.U.asTypeOf(regs)
        error := 0.U.asTypeOf(error)
        count := 0.U
      }
    }
  }
  val a = regs(0)
  val b = regs(1)
  val both = a.enabled && b.enabled
  when(state === sBusy) {
    when(a.valid && b.valid && (a.enabled || b.enabled) &&
      (!both || (a.device === b.device && a.kind =/= b.kind && !a.overlaps(b.base, b.end)))) {
      state := sRun
      bypass := selected
      seen := 0.U
    }.otherwise {
      state := sFault
      val bad = Mux(!a.valid, 0.U, Mux(!b.valid, 1.U, 65535.U))
      error.record(1.U, Mux(!a.valid, a.base, Mux(!b.valid, b.base, 0.U)), bad)
    }
  }
  when(state === sDrain && idle) { state := sHalted; bypass := false.B }
  when(fault.code =/= 0.U && (state === sRun || state === sDrain)) {
    state := sFault
    when(error.code === 0.U) { error := fault }
  }
}
