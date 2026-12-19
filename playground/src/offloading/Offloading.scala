package offloading

import axi._
import chisel3._
import chisel3.util._

/** The deployed interconnect assigns a master-port prefix above the four
  * transaction bits. Bind this prefix to the trusted platform device map.
  * The two source codes can be changed for a simulation fixture.
  */
class Offloading(port0: Int = 0, port1: Int = 1) extends Module {
  override def desiredName = "DBChecker"
  val m_axi_io_rx = IO(new AxiMaster(64, 128, idWidth = 5))
  val s_axi_io_rx = IO(new AxiSlave(64, 128, idWidth = 5))
  val m_axi_dbte = IO(new AxiMaster(48, 128))
  val s_axil_ctrl = IO(new AxiLiteSlave(32, 32))
  val debug_if = IO(new Bundle {
    val flow = Output(UInt(128.W))
    val ctrl = Output(UInt(128.W))
  })
  // Offloading never issues a DDR metadata lookup.
  m_axi_dbte.ar.valid := false.B
  m_axi_dbte.aw.valid := false.B
  m_axi_dbte.w.valid := false.B
  m_axi_dbte.ar.bits := 0.U.asTypeOf(m_axi_dbte.ar.bits)
  m_axi_dbte.aw.bits := 0.U.asTypeOf(m_axi_dbte.aw.bits)
  m_axi_dbte.w.bits := 0.U.asTypeOf(m_axi_dbte.w.bits)
  m_axi_dbte.r.ready := false.B
  m_axi_dbte.b.ready := false.B
  val ctrl = Module(new Control)
  ctrl.bus <> s_axil_ctrl
  val table = Module(new GrantTable)
  table.clear := ctrl.clear

  val upstream = Wire(chiselTypeOf(s_axi_io_rx))
  upstream.initDefault()
  upstream.r.bits.user := 0.U
  val downstream = Wire(chiselTypeOf(m_axi_io_rx))
  def source(id: UInt): UInt = Mux(id(4), port1.U(32.W), port0.U(32.W))
  val pendingFault = RegInit(0.U.asTypeOf(new Fault))
  val stopping = ctrl.failed || pendingFault.code.orR
  for (b <- 0 until 2) {
    val q = Mux(ctrl.rings(0).kind === (b+1).U, ctrl.rings(0), ctrl.rings(1))
    table.depth(b) := RegNext(Mux(q.kind === (b+1).U, q.size(13, 4), 0.U), 0.U)
  }
  val retired = table.retire.map(_.orR).reduce(_ || _)
  val wr = new WritePath(this)
  val rd = new ReadPath(this)
  wr.readCount := rd.inflight
  wr.readDone := rd.pop
  ctrl.denied := RegNext(wr.deny +& rd.deny, 0.U(2.W))
  // Diagnostic image only. In native mode every AXI channel connects
  // directly, including all payload, ID, response and handshake signals.
  // The inactive checker's request and response interfaces see no fires.
  val in = s_axi_io_rx
  val out = m_axi_io_rx
  val direct = ctrl.direct
  def route[T <: Data](src: DecoupledIO[T], dst: DecoupledIO[T],
                       ingress: DecoupledIO[T], egress: DecoupledIO[T]): Unit = {
    ingress.bits := src.bits
    ingress.valid := !direct && src.valid
    egress.ready := !direct && dst.ready
    dst.valid := Mux(direct, src.valid, egress.valid)
    dst.bits := egress.bits
    when(direct) { dst.bits := src.bits }
    src.ready := Mux(direct, dst.ready, ingress.ready)
  }
  route(in.ar, out.ar, upstream.ar, downstream.ar)
  route(in.aw, out.aw, upstream.aw, downstream.aw)
  route(in.w, out.w, upstream.w, downstream.w)
  route(out.r, in.r, downstream.r, upstream.r)
  route(out.b, in.b, downstream.b, upstream.b)

  // STOP follows adapter quiescence. Keep routing while either half of
  // a write, a partial W burst, or a read/write response is outstanding.
  def empty(push: Bool, pop: Bool): Bool = {
    val n = RegInit(0.U(16.W))
    when(direct && push =/= pop) {
      when(push) { assert(!n.andR); n := n + 1.U }
        .otherwise { assert(n.orR); n := n - 1.U }
    }
    !n.orR
  }
  val arEmpty = empty(in.ar.fire, in.r.fire && in.r.bits.last)
  val awEmpty = empty(in.aw.fire, in.b.fire)
  val wEmpty = empty(in.w.fire && in.w.bits.last, in.b.fire)
  val partial = RegInit(false.B)
  when(direct && in.w.fire) { partial := !in.w.bits.last }
  val quiet = !(in.ar.valid || in.aw.valid || in.w.valid || out.r.valid || out.b.valid)
  val drained = arEmpty && awEmpty && wEmpty && !partial && quiet
  ctrl.idle := Mux(direct, drained, wr.idle && rd.idle && quiet && !pendingFault.code.orR)
  val tagR = in.ar.fire && in.ar.bits.addr(63,48).orR
  val tagW = in.aw.fire && in.aw.bits.addr(63,48).orR
  val busError = (in.r.fire && in.r.bits.resp.orR) || (in.b.fire && in.b.bits.resp.orR)
  ctrl.activity := Cat(busError, retired, tagW, tagR, table.publish.valid,
    direct && out.aw.fire, direct && out.ar.fire)
  when(direct) {
    assert(!table.publish.valid && !retired && rd.idle && wr.idle)
  }
  pendingFault := Mux(wr.fault.code.orR, wr.fault, rd.fault)
  ctrl.fault := pendingFault

  debug_if.flow := Cat(rd.req.a.addr, wr.req.a.addr)
  debug_if.ctrl := Cat(ctrl.status, ctrl.fault.code, table.publish.valid,
    table.publish.bits, rd.state, wr.state, rd.deny, wr.deny,
    wr.ddPending, retired, rd.inflight, wr.rxPending,
    rd.req.source(7, 0), wr.req.source(7, 0))
}
