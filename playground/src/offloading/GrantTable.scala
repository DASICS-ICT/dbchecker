package offloading

import chisel3._
import chisel3.util._

/** Both banks have a service port and an independent indexed DMA read port.
  * Staged rows are invisible until the whole burst commits in a single cycle.
  */
class GrantTable extends Module {
  val clear = IO(Input(Bool()))
  val close = IO(Input(UInt(1024.W)))
  val retire = IO(Input(UInt(1024.W)))
  val active = IO(Output(UInt(1024.W)))
  val closing = IO(Output(UInt(1024.W)))
  val lookup = IO(Input(Vec(2, Valid(UInt(9.W)))))
  val data = IO(Output(Vec(2, new Metadata)))

  val begin = IO(Input(Bool()))
  val first = IO(Input(UInt(10.W)))
  val count = IO(Input(UInt(6.W)))
  val stale = IO(Input(Bool()))
  val abort = IO(Input(Bool()))
  val ringConflict = IO(Input(Bool()))
  val cursor = IO(Output(UInt(5.W)))
  val word = IO(Input(UInt(128.W)))
  val candidate = IO(Output(new Metadata))
  val done = IO(Output(Bool()))
  val error = IO(Output(UInt(3.W)))

  val live = RegInit(0.U(1024.W))
  val draining = RegInit(0.U(1024.W))
  // A cleared row's BRAM payload is inaccessible. The first use starts at generation 1.
  val seen = RegInit(0.U(1024.W))
  val staged = RegInit(0.U(1024.W))
  val idle :: fetch :: decode :: compare :: reread :: scan :: write :: publish :: Nil = Enum(8)
  val state = RegInit(idle)
  val pos = RegInit(0.U(5.W))
  // A checked burst cannot cross a ring boundary. The bank stays
  // constant for all slots, independent of the slot adder carry.
  val bank = first(9)
  val slot = first(8, 0) + pos
  val row = Cat(bank, slot)
  val entry = Reg(new Metadata)
  val validWord = RegNext(Descriptor.valid(word, bank))
  val scanAddr = RegInit(0.U(9.W))
  val serviceAddr = Mux(state === scan, scanAddr, slot)
  val service = Wire(Vec(2, new Metadata))
  val scanValid = ShiftRegister(state === scan, 2, false.B, true.B)
  val prev = RegNext(RegNext(scanAddr))
  // Register both bank comparisons before the fault and publication logic.
  // The last indication must have exactly the same latency as a conflict.
  val scanLast = RegNext(scanValid && prev.andR, false.B)
  val conflict = Wire(Vec(2, Bool()))
  val pending = Wire(Vec(2, Bool()))
  val newRow = UIntToOH(row, 1024)

  for (b <- 0 until 2) {
    val mem = SyncReadMem(512, UInt(112.W))
    val store = state === write && bank === b.U
    service(b) := RegNext(mem.readWrite(serviceAddr, entry.asUInt,
      state === fetch || state === scan || store, store)).asTypeOf(new Metadata)
    data(b) := RegNext(mem.read(lookup(b).bits, lookup(b).valid)).asTypeOf(new Metadata)
    val scanned = Cat(b.U(1.W), prev)
    val overlap = entry.base < service(b).end && service(b).base < entry.end
    conflict(b) := RegNext(scanValid && (live | staged)(scanned) && overlap, false.B)
    pending(b) := RegNext(scanValid && draining(scanned) && overlap, false.B)
    when(store && lookup(b).valid && lookup(b).bits === slot) {
      assert(!live(row)) // A concurrent lookup cannot consume an unpublished row.
    }
  }
  val old = service(bank)
  val same = RegNext(entry.base === old.base && entry.length === old.length)
  val previouslySeen = RegNext(seen(row))
  val existing = RegNext(live(row))
  active := live
  closing := draining
  cursor := pos
  candidate := entry
  done := false.B
  error := 0.U
  def advance(): Unit = {
    when(pos +& 1.U === count) {
      state := publish
    }.otherwise {
      pos := pos + 1.U
      state := fetch
    }
  }
  switch(state) {
    is(idle) {
      when(begin) {
        pos := 0.U
        staged := 0.U
        state := fetch
      }
    }
    is(fetch) {
      entry.base := word(63, 0)
      entry.length := Descriptor.length(word, bank)
      state := decode
    }
    is(decode) {
      when(!validWord) { error := 2.U }
      state := compare
    }
    is(compare) {
      when(existing) {
        state := reread
      }.elsewhen(ringConflict) {
        error := 6.U
      }.otherwise {
        entry.generation := Mux(previouslySeen, old.generation + 1.U, 1.U)
        scanAddr := 0.U
        state := Mux((live | staged | draining).orR, scan, write)
      }
    }
    is(reread) {
      when(!same) { error := 3.U }
      advance()
    }
    is(scan) {
      // A closing conflict must be rechecked after the independent B channel retires.
      scanAddr := scanAddr + 1.U
      when(conflict.asUInt.orR) {
        error := 6.U
      }.elsewhen(pending.asUInt.orR) {
        state := fetch
      }.elsewhen(scanLast) {
        state := write
      }
    }
    is(write) {
      staged := staged | newRow
      advance()
    }
    is(publish) { done := true.B }
  }
  // Only one descriptor read can be in flight. A change to its active snapshot
  // proves a DD has intervened. A newer grant cannot pass this one.
  when(state =/= idle && stale) { error := 3.U }
  when(error =/= 0.U || abort) { done := true.B }
  when(done) { state := idle }
  val commit = state === publish && !stale && !abort
  val add = Mux(commit, staged, 0.U)
  live := (live & ~close) | add
  draining := (draining | close) & ~retire
  seen := seen | add
  when(clear) {
    live := 0.U
    draining := 0.U
    seen := 0.U
    state := idle
  }
  assert(!(live & draining).orR)
  assert(!(add & (live | draining | close)).orR)
  assert(!(retire & ~draining).orR)
}
