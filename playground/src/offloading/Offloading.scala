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

  val upstream = s_axi_io_rx
  upstream.initDefault()
  upstream.r.bits.user := 0.U
  val downstream = m_axi_io_rx
  def source(id: UInt): UInt = Mux(id(4), port1.U(32.W), port0.U(32.W))
  val txBusy = Wire(Bool())
  val txRow = Wire(UInt(10.W))
  val wr = new WritePath(this)
  val writeError = RegNext(wr.fault.code.orR, false.B)
  val rd = new ReadPath(this)
  txBusy := rd.txOutstanding
  txRow := rd.req.row
  ctrl.denied := RegNext(wr.deny +& rd.deny, 0.U(2.W))
  ctrl.idle := wr.idle && rd.idle
  ctrl.fault := Mux(wr.fault.code.orR, wr.fault, rd.fault)
  table.abort := ctrl.failed || writeError

  // Probe architectural events, not the contents of an uncommitted table row.
  debug_if.flow := Cat(rd.req.a.addr, wr.req.a.addr)
  debug_if.ctrl := Cat(ctrl.status, ctrl.fault.code, table.done, table.error,
    table.first, table.cursor, rd.state, wr.state, rd.deny, wr.deny,
    table.close.orR, table.retire.orR, rd.txOutstanding, table.candidate.generation,
    rd.req.source(7, 0), wr.req.source(7, 0))
}
