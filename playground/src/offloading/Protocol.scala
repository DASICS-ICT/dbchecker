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
  def offset(beat: UInt): UInt = aligned(3, 0) +& (beat << a.size)
  def lanes(beat: UInt): UInt = {
    val lo = Mux(beat === 0.U, addr(3, 0), offset(beat)(3, 0))
    val hi = offset(beat)(3, 0) +& bytes
    VecInit((0 until 16).map(i => lo <= i.U && i.U < hi)).asUInt
  }
  def tagged(q: RingConfig, write: Boolean): Bool = {
    val kind = if (write) 1 else 2
    index >= 1.U && index <= 1024.U && q.kind === kind.U &&
      row(9) === (kind == 2).B && row(8, 0) < (q.size >> 4) && source === q.device
  }
}

class RingAccess(req: Request, qs: Vec[RingConfig]) {
  val group = qs(1).overlaps(req.addr, req.end)
  val hit = group || qs(0).overlaps(req.addr, req.end)
  val q = qs(group)
  val valid = req.validBurst && req.index === 0.U && req.source === q.device &&
    q.base <= req.addr && req.end <= q.end && req.addr(3, 0) === 0.U && req.end(3, 0) === 0.U
  val slot = ((req.addr - q.base) >> 4)(8, 0)
  val first = Cat(q.tx, slot)
  val count = ((req.end - req.addr) >> 4)(5, 0)
  val mask = (((1.U(33.W) << count) - 1.U)(31, 0) << first)(1023, 0)
}

object Descriptor {
  def inject(word: UInt, row: UInt): UInt =
    Cat(word(127, 64), (row +& 1.U).pad(16), word(47, 0))

  def length(word: UInt, tx: Bool): UInt = Mux(tx, word(79, 64), 2048.U)
  def valid(word: UInt, tx: Bool): Bool = {
    val len = length(word, tx)
    val format = Mux(tx, word(95, 80) === "h2b30".U && len > 0.U &&
      len <= 1514.U && word(127, 96) === (len << 14), word(127, 64) === 0.U)
    format && word(63, 0) +& len <= (BigInt(1) << 48).U
  }
}

class Metadata extends Bundle {
  val base = UInt(64.W)
  val length = UInt(16.W)
  val generation = UInt(32.W)
  def end: UInt = base +& length
  def covers(lo: UInt, hi: UInt): Bool = lo < hi && base <= lo && hi <= end
}
