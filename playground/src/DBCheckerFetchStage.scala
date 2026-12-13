package DBChecker

import chisel3._
import chisel3.util._

/** P0: preserve one ring identity and its operands until Range accepts it. */
class DBCheckerFetchStage extends Module {
  val in = IO(Flipped(Decoupled(new DBCheckerFetchPacket)))
  val out = IO(Decoupled(new DBCheckerFetchPacket))
  val occupied = RegInit(false.B)
  val packet = Reg(new DBCheckerFetchPacket)
  in.ready := !occupied || out.ready
  out.valid := occupied
  out.bits := packet
  when(in.ready) {
    occupied := in.valid
    when(in.valid) { packet := in.bits }
  }
}
