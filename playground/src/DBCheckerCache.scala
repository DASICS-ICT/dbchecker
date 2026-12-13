package DBChecker

import chisel3._
import chisel3.util._

/** Ordinary direct-mapped entries plus dedicated rows for indices FFE0..FFFF. */
class DBCheckerCache extends Module {
  val lookup_req = IO(Flipped(Decoupled(new DBCheckerMetaKey)))
  val lookup_done = IO(Valid(new DBCheckerMetaDone))
  val fill_offer = IO(Flipped(Valid(new DBCheckerFill)))
  val fill_take = IO(Output(Bool()))
  val free_window = IO(Input(new DBCheckerFreeWindow))
  val revoked_now = IO(Input(UInt(DBCheckerConfig.requestDepth.W)))
  val free_start = IO(Input(Bool()))
  val free_done = IO(Output(Bool()))
  val cache_ready = IO(Output(Bool()))

  private val n = DBCheckerConfig.cacheEntries
  private val addrBits = log2Ceil(n)
  private val tagBits = 16 - addrBits
  private val p = DBCheckerConfig.pinnedEntries
  private val pinnedBits = log2Ceil(p)
  private val clearBits = log2Ceil(n max p)
  val data = SyncReadMem(n, UInt(128.W))
  val tags = SyncReadMem(n, UInt(tagBits.W))
  val valid = RegInit(VecInit(Seq.fill(n)(false.B)))
  val pinnedData = SyncReadMem(p, UInt(128.W))
  val pinnedValid = RegInit(VecInit(Seq.fill(p)(false.B)))
  def addr(idx: UInt): UInt = idx(addrBits - 1, 0)
  def tag(idx: UInt): UInt = idx(15, addrBits)
  def pinned(idx: UInt): Bool = idx(15, pinnedBits) === (DBCheckerConfig.pinnedBase >> pinnedBits).U
  def pinnedAddr(idx: UInt): UInt = idx(pinnedBits - 1, 0)

  cache_ready := !reset.asBool
  // Ring validates the selected identity against same-cycle FREE before
  // asserting valid. Ready expresses cache availability, not a second copy of
  // that identity check feeding back into Ring's state-write enables.
  lookup_req.ready := cache_ready && !(free_window.active && free_window.clear_all)
  when(lookup_req.fire) {
    assert(!revoked_now(lookup_req.bits.slot))
    assert(!free_window.matches(lookup_req.bits.index))
  }
  val lookupPinned = pinned(lookup_req.bits.index)
  val fillPinned = pinned(fill_offer.bits.key.index)
  val readData = data.read(addr(lookup_req.bits.index), lookup_req.fire && !lookupPinned)
  val readTag = tags.read(addr(lookup_req.bits.index), lookup_req.fire && !lookupPinned)
  val readPinnedData = pinnedData.read(pinnedAddr(lookup_req.bits.index), lookup_req.fire && lookupPinned)
  val responseValid = RegNext(lookup_req.fire, false.B)
  val responseKey = RegEnable(lookup_req.bits, lookup_req.fire)
  val responsePinned = RegEnable(lookupPinned, lookup_req.fire)
  val sampledValid = RegEnable(Mux(lookupPinned,
    pinnedValid(pinnedAddr(lookup_req.bits.index)), valid(addr(lookup_req.bits.index))), lookup_req.fire)

  // Forward both data and identity on read/write collisions, never only one.
  fill_take := fill_offer.valid && cache_ready && !free_window.active && !revoked_now(fill_offer.bits.key.slot)
  // Equal row numbers in different banks are not a read/write collision.
  val sameRow = lookupPinned === fillPinned && Mux(lookupPinned,
    pinnedAddr(lookup_req.bits.index) === pinnedAddr(fill_offer.bits.key.index),
    addr(lookup_req.bits.index) === addr(fill_offer.bits.key.index))
  val forward = lookup_req.fire && fill_take && sameRow
  val forwardValid = RegNext(forward, false.B)
  // Capture every accepted fill independently of lookup selection. Only the
  // one-bit forwardValid waits for the read/write collision decision.
  val forwardData = RegEnable(fill_offer.bits.dbte, fill_take)
  val forwardTag = RegEnable(tag(fill_offer.bits.key.index), fill_take)
  val resultData = Mux(forwardValid, forwardData, Mux(responsePinned, readPinnedData, readData))
  val resultTag = Mux(forwardValid, forwardTag, readTag)
  val mtdt = resultData.asTypeOf(new DBCheckerMtdt)
  val hit = (sampledValid || forwardValid) &&
    (responsePinned || resultTag === tag(responseKey.index)) && mtdt.v && !mtdt.no_cache &&
    mtdt.index_offset === responseKey.index(3, 0) && responseKey.index =/= 0.U
  lookup_done.valid := responseValid
  lookup_done.bits.key := responseKey
  lookup_done.bits.dbte := resultData
  // The slot cannot retire before this response; its latest revocation wins.
  lookup_done.bits.status := Mux(revoked_now(responseKey.slot),
    DBCheckerMetaStatus.cancelled, Mux(hit, DBCheckerMetaStatus.data, DBCheckerMetaStatus.miss))

  when(fill_take) {
    assert(fill_offer.bits.dbte.asTypeOf(new DBCheckerMtdt).v)
    assert(!fill_offer.bits.dbte.asTypeOf(new DBCheckerMtdt).no_cache)
    when(fillPinned) {
      pinnedData.write(pinnedAddr(fill_offer.bits.key.index), fill_offer.bits.dbte)
      pinnedValid(pinnedAddr(fill_offer.bits.key.index)) := true.B
    }.otherwise {
      data.write(addr(fill_offer.bits.key.index), fill_offer.bits.dbte)
      tags.write(addr(fill_offer.bits.key.index), tag(fill_offer.bits.key.index))
      valid(addr(fill_offer.bits.key.index)) := true.B
    }
  }

  // Exact FREE verifies the cache tag; clear_all scans the valid array. No
  // cache writes are accepted during either operation. Query completions do
  // not need to drain before acknowledging: their own response match wins.
  val freePinned = pinned(free_window.index)
  val freeTag = tags.read(addr(free_window.index), free_start && !free_window.clear_all && !freePinned)
  val exactPending = RegNext(free_start && !free_window.clear_all, false.B)
  val clearing = RegInit(false.B)
  val clearPtr = RegInit(0.U(clearBits.W))
  when(free_start && free_window.clear_all) {
    clearing := true.B
    clearPtr := 0.U
  }
  free_done := false.B
  when(exactPending) {
    when(freePinned) {
      pinnedValid(pinnedAddr(free_window.index)) := false.B
    }.elsewhen(valid(addr(free_window.index)) && freeTag === tag(free_window.index)) {
      valid(addr(free_window.index)) := false.B
    }
    free_done := true.B
  }
  when(clearing) {
    when(clearPtr < n.U) { valid(clearPtr(addrBits - 1, 0)) := false.B }
    when(clearPtr < p.U) { pinnedValid(clearPtr(pinnedBits - 1, 0)) := false.B }
    when(clearPtr === ((n max p) - 1).U) {
      clearing := false.B
      free_done := true.B
    }.otherwise {
      clearPtr := clearPtr + 1.U
    }
  }
}
