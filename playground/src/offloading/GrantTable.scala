package offloading

import chisel3._
import chisel3.util._

/** One descriptor commits per clock. Only data lookups read the RAM. */
class GrantTable extends Module {
  val clear = IO(Input(Bool()))
  val depth = IO(Input(Vec(2, UInt(10.W))))
  val retire = IO(Input(Vec(2, UInt(10.W))))
  val windows = IO(Output(Vec(2, new Window)))
  val lookup = IO(Input(Vec(2, Valid(UInt(9.W)))))
  val data = IO(Output(Vec(2, new Metadata)))
  val publish = IO(Input(Valid(UInt(10.W))))
  val entry = IO(Input(new Metadata))
  require(entry.getWidth == 128)

  val row = publish.bits
  for (b <- 0 until 2) {
    val current = RegInit(0.U.asTypeOf(new Window))
    windows(b) := current
    val mask = (depth(b) - 1.U)(8, 0)
    val take = retire(b)
    val store = publish.valid && row(9) === b.U
    // Both ports may commit in one cycle. Neither observes the other's update.
    when(clear) {
      current := 0.U.asTypeOf(new Window)
    }.otherwise {
      when(take.orR) { current.head := (current.head + take)(8, 0) & mask }
      when(store) { current.tail := (current.tail + 1.U) & mask }
      current.used := current.used + store - take
    }
    assert(take <= current.used)
    when(store) { assert(row(8, 0) === current.tail && current.used < depth(b)) }
    when(depth(b).orR && !clear) {
      assert(current.used <= depth(b))
      assert(((current.head + current.used)(8, 0) & mask) === current.tail)
    }
    val mem = SyncReadMem(512, UInt(128.W))
    when(store) {
      mem.write(row(8, 0), entry.asUInt)
      assert(entry.read === row(9) && entry.write =/= row(9))
      assert(!lookup(b).valid || lookup(b).bits =/= row(8, 0))
    }
    data(b) := RegNext(mem.read(lookup(b).bits, lookup(b).valid)).asTypeOf(new Metadata)
  }
}
