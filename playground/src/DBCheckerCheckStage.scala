package DBChecker

import chisel3._
import chisel3.util._

/** P2: base authorization result. Output applies the latest FREE revocation. */
class DBCheckerCheckStage extends Module with DBCheckerConst {
  val in = IO(Flipped(Decoupled(new DBCheckerRangePacket)))
  val out = IO(Decoupled(new DBCheckerCheckPacket))
  val occupied = RegInit(false.B)
  val packet = Reg(new DBCheckerCheckPacket)
  in.ready := !occupied || out.ready
  out.valid := occupied
  out.bits := packet

  val request = in.bits.request
  val mtdt = in.bits.dbte.asTypeOf(new DBCheckerMtdt)
  val invalid = in.bits.key.index === 0.U || !mtdt.v
  val below = in.bits.access_lo < mtdt.bnd_lo
  val boundError = below || in.bits.last_byte >= mtdt.bnd_hi.pad(49) || in.bits.format_error
  val permissionError = Mux(request.is_write, !mtdt.w, !mtdt.r)
  val deviceError = mtdt.dev_id =/= request.axi_a.id(4)
  val info = Wire(new DBCheckerErrInfo)
  info.err_mtdt_index := in.bits.key.index
  info.err_info := Mux(invalid, 0.U,
    Mux(boundError, Mux(in.bits.format_error, 2.U, !below),
      Mux(permissionError, request.is_write.asUInt,
        Cat(mtdt.dev_id.pad(8), Cat(0.U(7.W), request.axi_a.id(4))))))
  when(in.ready) {
    occupied := in.valid
    when(in.valid) {
      packet.key := in.bits.key
      packet.request := request
      packet.error := !request.bypass && (invalid || boundError || permissionError || deviceError)
      packet.error_info.typ := Mux(invalid, err_mtdt_finv,
        Mux(boundError, err_bnd_farea, Mux(permissionError, err_bnd_ftype, err_wrong_dev)))
      packet.error_info.info := info.asUInt
      packet.error_info.addr := request.axi_a.addr
    }
  }
}
