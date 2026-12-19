package offloading

import chisel3._
import chisel3.util._

/** One descriptor commits per clock. Only data lookups read the RAM. */
class GrantTable extends Module {
  val clear = IO(Input(Bool()))
  val retire = IO(Input(UInt(1024.W)))
  val active = IO(Output(UInt(1024.W)))
  val lookup = IO(Input(Vec(2, Valid(UInt(9.W)))))
  val data = IO(Output(Vec(2, new Metadata)))
  val publish = IO(Input(Valid(UInt(10.W))))
  val entry = IO(Input(new Metadata))
  require(entry.getWidth == 128)

  val live = RegInit(0.U(1024.W))
  val row = publish.bits
  val add = Mux(publish.valid, UIntToOH(row, 1024), 0.U)
  active := live
  live := (live & ~retire) | add
  when(clear) {
    live := 0.U
  }
  for (b <- 0 until 2) {
    val mem = SyncReadMem(512, UInt(128.W))
    val store = publish.valid && row(9) === b.U
    when(store) {
      mem.write(row(8, 0), entry.asUInt)
      assert(entry.read === row(9) && entry.write =/= row(9))
      assert(!lookup(b).valid || lookup(b).bits =/= row(8, 0))
    }
    data(b) := RegNext(mem.read(lookup(b).bits, lookup(b).valid)).asTypeOf(new Metadata)
  }
  assert(!(add & live).orR)
  assert(!(retire & ~live).orR)
}
