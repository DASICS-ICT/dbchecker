package offloading

import axi._
import chisel3._
import chisel3.util._

class RingConfig extends Bundle {
  val device = UInt(32.W)
  val base = UInt(64.W)
  val size = UInt(32.W)
  val kind = UInt(32.W)
  val capacity = UInt(32.W)

  def enabled: Bool = kind =/= 0.U
  def tx: Bool = kind === 2.U
  // The trusted ring configuration grants the device both descriptor
  // fetches and completion writes. No other control region is mapped.
  def readable: Bool = enabled
  def writable: Bool = enabled
  def end: UInt = base +& size
  def overlaps(lo: UInt, hi: UInt): Bool = enabled && lo < end && base < hi
  def valid: Bool = !enabled || (
    ((kind === 1.U && capacity === 2048.U) || (tx && capacity === 0.U)) &&
    Seq(1024, 2048, 4096, 8192).map(n => size === n.U).reduce(_ || _) &&
    base(6, 0) === 0.U && end <= (BigInt(1) << 48).U)
}

class Fault extends Bundle {
  val code = UInt(3.W)
  val group = UInt(16.W)
  val slot = UInt(16.W)
  val address = UInt(64.W)

  def record(c: UInt, a: UInt, g: UInt = 65535.U, s: UInt = 65535.U): Unit = {
    code := c
    group := g
    slot := s
    address := a
  }
}

class Request extends Bundle {
  val a = new AxiAddr(64, 128, 5)
  val source = UInt(32.W)
  val admitted = Bool()

  def addr: UInt = a.addr(47, 0)
  def index: UInt = a.addr(63, 48)
  def row: UInt = (index - 1.U)(9, 0)
  def beats: UInt = a.len +& 1.U
  def bytes: UInt = (1.U(5.W) << a.size)(4, 0)
  def aligned: UInt = addr & ~(bytes - 1.U).pad(48)
  def end: UInt = aligned +& (beats << a.size)
  def validBurst: Bool = a.burst === 1.U && a.size <= 4.U && !a.lock &&
    (beats << a.size) <= 512.U && addr(47, 12) === (end - 1.U)(48, 12)
  def lanes(offset: UInt, first: Bool): UInt = {
    val lo = Mux(first, addr(3, 0), offset(3, 0))
    val hi = offset(3, 0) +& bytes
    VecInit((0 until 16).map(i => lo <= i.U && i.U < hi)).asUInt
  }
  def tagged(q: RingConfig, write: Boolean): Bool = {
    val kind = if (write) 1 else 2
    index >= 1.U && index <= 1024.U && q.kind === kind.U &&
      row(9) === (kind == 2).B && row(8, 0) < (q.size >> 4) && source === q.device
  }
}

/** Hold the request through classification and issue. Stage the end address,
  * region decode, slot bounds, and batch mask before issuing any AXI request.
  */
class RingAccess(req: Request, qs: Vec[RingConfig], write: Boolean) {
  val end = RegNext(req.end)
  val burst = RegNext(req.validBurst)
  val group = RegNext(qs(1).overlaps(req.addr, end))
  val hit = group || RegNext(qs(0).overlaps(req.addr, end))
  val q = qs(group)
  val tx = RegNext(q.tx)
  val valid = RegNext((if (write) q.writable else q.readable) && req.index === 0.U && req.source === q.device &&
    q.base <= req.addr && end <= q.end && req.addr(3, 0) === 0.U && end(3, 0) === 0.U)
  val slot = RegNext(((req.addr - q.base) >> 4)(8, 0))
  val first = Cat(tx, slot)
  val count = RegNext(((end - req.addr) >> 4)(5, 0))
  val mask = RegNext((((1.U(33.W) << count) - 1.U)(31, 0) << first)(1023, 0))
}

/** RX covers the written slots. TX covers the circular interval from
  * the oldest unreclaimed slot through the last written DD. The original
  * AXI write stays unchanged. The writer holds its request until B.
  */
class Completion(ring: RingAccess, head: UInt) {
  // Both ends are descriptor-aligned. Only nine slot bits are needed,
  // including when the base is not aligned to the size of the ring.
  val last = RegNext(ring.end(12, 4) - ring.q.base(12, 4) - 1.U)
  val maxSlot = RegNext((ring.q.size(13, 4) - 1.U)(8, 0))
  val next = Mux(last === maxSlot, 0.U, last + 1.U)
  val wraps = head > last
  val first = Mux(ring.tx, head, ring.slot)

  private def overlaps(lo: UInt, hi: UInt): Bool =
    Mux(ring.tx && wraps, lo <= last || hi >= first, lo <= last && hi >= first)
  def contains(row: UInt): Bool =
    row(9) === ring.tx && overlaps(row(8, 0), row(8, 0))
  def intersects(read: RingAccess): Bool =
    read.tx === ring.tx && overlaps(read.slot, read.slot + read.count - 1.U)

  // Compute the bitmap in parallel while the writer checks the header.
  // Small rings wrap at their configured depth, never at the bank limit.
  val txMask = RegNext(VecInit((0 until 512).map { i =>
    val beforeEnd = i.U <= last
    val afterHead = i.U >= head
    i.U <= maxSlot && Mux(wraps, afterHead || beforeEnd, afterHead && beforeEnd)
  }).asUInt)
  val mask = Mux(ring.tx, Cat(txMask, 0.U(512.W)), ring.mask)
}

object Descriptor {
  def inject(word: UInt, row: UInt): UInt =
    Cat(word(127, 64), Cat(0.U(5.W), row(9, 0) +& 1.U), word(47, 0))

  def length(word: UInt, tx: Bool): UInt = Mux(tx, word(79, 64), 2048.U)
  def valid(word: UInt, tx: Bool): Bool = {
    val len = length(word, tx)
    // RS (bit 27) controls reporting, not permission. Keep all other
    // command bits fixed for the single-segment advanced data format.
    val format = Mux(tx, (word(95, 80) & "hf7ff".U) === "h2330".U && len > 0.U &&
      len <= 1514.U && word(127, 96) === (len << 14), word(127, 64) === 0.U)
    format && word(63, 0) +& len <= (BigInt(1) << 48).U
  }
}

class Metadata extends Bundle {
  val base = UInt(64.W)
  val length = UInt(16.W)
  val read = Bool()
  val write = Bool()
  val reserved = UInt(46.W)
  def end: UInt = base +& length
  def permitsWrite(lo: UInt, hi: UInt): Bool = write && lo < hi && base <= lo && hi <= end
  def permitsRead(addr: UInt, firstEnd: UInt, lastStart: UInt): Bool =
    read && length.orR && addr < end && firstEnd > base && lastStart < end
}
