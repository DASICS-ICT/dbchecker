package offloading

import chisel3._
import chisel3.util._

/** One descriptor commits per clock. Only data lookups read the RAM. */
class GrantTable extends Module {
  val clear = IO(Input(Bool()))
  val close = IO(Input(UInt(1024.W)))
  val retire = IO(Input(UInt(1024.W)))
  val active = IO(Output(UInt(1024.W)))
  val closing = IO(Output(UInt(1024.W)))
  val lookup = IO(Input(Vec(2, Valid(UInt(9.W)))))
  val data = IO(Output(Vec(2, new Metadata)))
  val publish = IO(Input(Valid(UInt(10.W))))
  val entry = IO(Input(new Metadata))
  require(entry.getWidth == 128)

  val live = RegInit(0.U(1024.W))
  val draining = RegInit(0.U(1024.W))
  val row = publish.bits
  val add = Mux(publish.valid, UIntToOH(row, 1024), 0.U)
  active := live
  closing := draining
  live := (live & ~close) | add
  draining := (draining | close) & ~retire
  when(clear) {
    live := 0.U
    draining := 0.U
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
  assert(!(live & draining).orR)
  assert(!(add & (live | draining | close)).orR)
  assert(!(retire & ~draining).orR)
}

/** Keep a row for each admitted data burst, including duplicates. Same-ID
  * responses are ordered. A DD only waits for matching outstanding rows.
  */
class Outstanding {
  val depth = 8
  val rows = Reg(Vec(depth, UInt(10.W)))
  val valid = RegInit(VecInit(Seq.fill(depth)(false.B)))
  val put = RegInit(0.U(3.W))
  val get = RegInit(0.U(3.W))
  val push = WireDefault(false.B)
  val pop = WireDefault(false.B)
  val row = WireDefault(0.U(10.W))
  val empty = !valid.asUInt.orR
  val full = valid(put)
  def intersects(r: RingAccess): Bool =
    VecInit(rows.indices.map(i => valid(i) && r.contains(rows(i)))).asUInt.orR
  when(push) {
    assert(!full)
    rows(put) := row
    valid(put) := true.B
    put := put + 1.U
  }
  when(pop) {
    assert(valid(get))
    valid(get) := false.B
    get := get + 1.U
  }
}
