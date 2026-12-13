package DBChecker

import chisel3._
import chisel3.util._

/** P1: range arithmetic ends here, before authorization and retire feedback. */
class DBCheckerRangeStage extends Module {
  val in = IO(Flipped(Decoupled(new DBCheckerFetchPacket)))
  val out = IO(Decoupled(new DBCheckerRangePacket))
  val occupied = RegInit(false.B)
  val packet = Reg(new DBCheckerRangePacket)
  in.ready := !occupied || out.ready
  out.valid := occupied
  out.bits := packet

  val a = in.bits.request.axi_a
  val address = a.addr(47, 0)
  val beatBytes = 1.U(9.W) << a.size
  val span = (a.len +& 1.U) << a.size
  val beatMask = (beatBytes - 1.U).pad(48)
  val spanMask = (span - 1.U).pad(48)
  val beatBase = address & ~beatMask
  val wrapBase = address & ~spanMask
  val isFixed = a.burst === 0.U
  val isWrap = a.burst === 2.U
  val legalWrap = (a.len === 1.U || a.len === 3.U || a.len === 7.U || a.len === 15.U) &&
    (address & beatMask) === 0.U
  when(in.ready) {
    occupied := in.valid
    when(in.valid) {
      packet.key := in.bits.key
      packet.request := in.bits.request
      packet.dbte := in.bits.dbte
      packet.access_lo := Mux(isWrap, wrapBase, address)
      packet.last_byte := Mux(isWrap, wrapBase, beatBase) +& Mux(isFixed, beatBytes - 1.U, span - 1.U)
      packet.format_error := a.size > 4.U || a.burst === 3.U || (isWrap && !legalWrap)
    }
  }
}
