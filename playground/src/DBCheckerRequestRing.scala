package DBChecker

import chisel3._
import chisel3.util._

/** Fixed slots survive issue until Output retires their request identity. */
class DBCheckerRequestRing extends Module with DBCheckerConst {
  val in = IO(Flipped(Decoupled(new DBCheckerRequest)))
  val issue = IO(Decoupled(new DBCheckerFetchPacket))
  val retire = IO(Flipped(Valid(new DBCheckerMetaKey)))
  val revoked_now = IO(Output(UInt(DBCheckerConfig.requestDepth.W)))
  val issued_count = IO(Output(UInt(2.W)))
  val lookup_req = IO(Decoupled(new DBCheckerMetaKey))
  val lookup_done = IO(Flipped(Valid(new DBCheckerMetaDone)))
  val refill_req = IO(Decoupled(new DBCheckerMetaKey))
  val refill_done = IO(Flipped(Valid(new DBCheckerRefillDone)))
  val refill_copy = IO(Flipped(Valid(new DBCheckerFill)))
  val free_window = IO(Input(new DBCheckerFreeWindow))
  val cache_ready = IO(Input(Bool()))
  val occupancy = IO(Output(UInt(log2Ceil(DBCheckerConfig.requestDepth + 1).W)))
  val head_wait = IO(Output(Bool()))

  private val n = DBCheckerConfig.requestDepth
  private val p = DBCheckerConfig.slotBits
  val needLookup = 0.U(3.W)
  val lookupOwned = 1.U(3.W)
  val needRefill = 2.U(3.W)
  val refillOwned = 3.U(3.W)
  val readyHit = 4.U(3.W)
  val readyFill = 5.U(3.W)
  val lookupReserved = 6.U(3.W)
  val refillReserved = 7.U(3.W)
  val valid = RegInit(VecInit(Seq.fill(n)(false.B)))
  val state = Reg(Vec(n, UInt(3.W)))
  val revoked = RegInit(VecInit(Seq.fill(n)(false.B)))
  val requests = Reg(Vec(n, new DBCheckerRequest))
  val hitData = Mem(n, UInt(128.W))
  val refillData = Mem(n, UInt(128.W))
  val head = RegInit(0.U(p.W))
  val tail = RegInit(0.U(p.W))
  val issuePtr = RegInit(0.U(p.W))
  val issued = RegInit(0.U(2.W))
  val count = RegInit(0.U(log2Ceil(n + 1).W))
  val lookupCursor = RegInit(0.U(p.W))
  val refillCursor = RegInit(0.U(p.W))
  val lookupPendingValid = RegInit(false.B)
  val lookupPendingSlot = Reg(UInt(p.W))
  val refillPendingValid = RegInit(false.B)
  val refillPendingSlot = Reg(UInt(p.W))
  def index(i: UInt): UInt = requests(i).axi_a.addr(63, 48)

  val revoke = VecInit((0 until n).map(i => valid(i) && !requests(i).bypass &&
    (revoked(i) || free_window.revokes(requests(i).axi_a.addr(63, 48)))))
  revoked_now := revoke.asUInt
  for (i <- 0 until n) {
    when(revoke(i)) { revoked(i) := true.B }
  }
  def owner(i: UInt): Bool = state(i) === lookupOwned || state(i) === refillOwned ||
    state(i) === lookupReserved || state(i) === refillReserved
  // Enqueue sends bypass/index-zero requests straight to readyHit; only a
  // lookup miss can enter needRefill. Candidate state already excludes both,
  // so arbitration need not wait for another comparison of the request index.
  def mayAcquire(i: Int): Bool = valid(i) && !revoked(i)
  for (i <- 0 until n) {
    when(valid(i) && (state(i) === needLookup || state(i) === needRefill)) {
      assert(!requests(i).bypass && requests(i).axi_a.addr(63, 48) =/= 0.U)
    }
  }

  // Round-robin picks only identities, not whole request records. Ingress and
  // completions update state independently; no waiter merging or CAM is used.
  // Reserve from registered state. Index selection and FREE admission happen
  // in the following cycle, after the selected slot has been locked.
  def choose(mask: UInt, cursor: UInt): UInt = {
    val above = mask & ((Fill(n, 1.U(1.W)) << cursor)(n - 1, 0))
    PriorityEncoder(Mux(above.orR, above, mask))
  }
  val lookupMask = VecInit((0 until n).map(i => mayAcquire(i) && state(i) === needLookup)).asUInt
  val refillMask = VecInit((0 until n).map(i => mayAcquire(i) && state(i) === needRefill)).asUInt
  val lookupSlot = choose(lookupMask, lookupCursor)
  val refillSlot = choose(refillMask, refillCursor)
  val acquiring = cache_ready && !(free_window.active && free_window.clear_all)
  val lookupCancel = lookupPendingValid && revoke(lookupPendingSlot)
  val refillCancel = refillPendingValid && revoke(refillPendingSlot)
  lookup_req.valid := acquiring && lookupPendingValid && !lookupCancel
  lookup_req.bits.slot := lookupPendingSlot
  lookup_req.bits.index := index(lookupPendingSlot)
  refill_req.valid := acquiring && refillPendingValid && !refillCancel
  refill_req.bits.slot := refillPendingSlot
  refill_req.bits.index := index(refillPendingSlot)
  // Downstream ready, not a same-cycle cancellation, permits replacement.
  // A cancelled candidate with a stalled consumer leaves an empty register
  // for the next cycle instead of feeding FREE back through arbitration.
  val lookupReserve = acquiring && (!lookupPendingValid || lookup_req.ready) && lookupMask.orR
  val refillReserve = acquiring && (!refillPendingValid || refill_req.ready) && refillMask.orR
  when(lookupCancel || lookup_req.fire) { lookupPendingValid := false.B }
  when(refillCancel || refill_req.fire) { refillPendingValid := false.B }
  when(lookupCancel) { state(lookupPendingSlot) := readyHit }
  when(refillCancel) { state(refillPendingSlot) := readyFill }
  when(lookup_req.fire) {
    assert(!revoke(lookupPendingSlot))
    state(lookupPendingSlot) := lookupOwned
  }
  when(refill_req.fire) {
    assert(!revoke(refillPendingSlot))
    state(refillPendingSlot) := refillOwned
  }
  when(lookupReserve) {
    lookupPendingValid := true.B
    lookupPendingSlot := lookupSlot
    state(lookupSlot) := lookupReserved
    lookupCursor := lookupSlot + 1.U
    assert(!(issue.fire && issue.bits.key.slot === lookupSlot))
    assert(!(retire.valid && retire.bits.slot === lookupSlot))
  }
  when(refillReserve) {
    refillPendingValid := true.B
    refillPendingSlot := refillSlot
    state(refillSlot) := refillReserved
    refillCursor := refillSlot + 1.U
    assert(!(issue.fire && issue.bits.key.slot === refillSlot))
    assert(!(retire.valid && retire.bits.slot === refillSlot))
  }
  when(lookupPendingValid) {
    assert(valid(lookupPendingSlot) && state(lookupPendingSlot) === lookupReserved)
  }
  when(refillPendingValid) {
    assert(valid(refillPendingSlot) && state(refillPendingSlot) === refillReserved)
  }
  for (i <- 0 until n) {
    when(valid(i) && state(i) === lookupReserved) {
      assert(lookupPendingValid && lookupPendingSlot === i.U)
    }
    when(valid(i) && state(i) === refillReserved) {
      assert(refillPendingValid && refillPendingSlot === i.U)
    }
  }
  when(lookup_done.valid) {
    val i = lookup_done.bits.key.slot
    assert(valid(i) && state(i) === lookupOwned)
    assert(index(i) === lookup_done.bits.key.index)
    when(lookup_done.bits.status === DBCheckerMetaStatus.data && !revoke(i)) {
      hitData.write(i, lookup_done.bits.dbte)
    }
    when(lookup_done.bits.status === DBCheckerMetaStatus.cancelled) { assert(revoke(i)) }
    state(i) := Mux(lookup_done.bits.status === DBCheckerMetaStatus.miss && !revoke(i),
      needRefill, readyHit)
  }
  // Refill releases bus credit on the original done event. Ring ownership
  // ends one cycle later, after this narrow notification register. The payload
  // has already been copied; this stage accepts one completion every cycle.
  val refillCompleteValid = RegNext(refill_done.valid, false.B)
  val refillComplete = RegEnable(refill_done.bits, refill_done.valid)
  dontTouch(refillComplete) // Keep key/status/credit visible to integration monitors.
  // Copying a payload does not make the request ready. The current Refill
  // owner pins its identity, including when FREE has already revoked it.
  when(refill_copy.valid) {
    val i = refill_copy.bits.key.slot
    assert(valid(i) && state(i) === refillOwned)
    assert(index(i) === refill_copy.bits.key.index)
    assert(!(refillCompleteValid && refillComplete.key.slot === i))
    refillData.write(i, refill_copy.bits.dbte)
  }
  when(refill_done.valid) {
    val i = refill_done.bits.key.slot
    assert(valid(i) && state(i) === refillOwned)
    assert(index(i) === refill_done.bits.key.index)
    when(refill_done.bits.used_credit) {
      assert(refill_copy.valid && refill_copy.bits.key.asUInt === refill_done.bits.key.asUInt)
    }.otherwise {
      assert(refill_done.bits.status === DBCheckerMetaStatus.cancelled)
    }
    when(refill_done.bits.status === DBCheckerMetaStatus.cancelled) { assert(revoke(i)) }
    assert(!(refillCompleteValid && refillComplete.key.slot === i))
  }
  when(refillCompleteValid) {
    val i = refillComplete.key.slot
    assert(valid(i) && state(i) === refillOwned)
    assert(index(i) === refillComplete.key.index)
    when(refillComplete.status === DBCheckerMetaStatus.cancelled) { assert(revoke(i)) }
    state(i) := readyFill
  }
  when(lookup_done.valid && refillCompleteValid) {
    assert(lookup_done.bits.key.slot =/= refillComplete.key.slot)
  }

  val noMetadata = requests(issuePtr).bypass || index(issuePtr) === 0.U || revoke(issuePtr)
  val metadataReady = state(issuePtr) === readyHit || state(issuePtr) === readyFill
  // An unfinished acquisition may issue as revoked only after revocation is
  // registered. This gives same-cycle reservation/FREE priority over issue
  // without feeding the arbitration result into the issue path. Bypass and
  // index-zero requests already enter readyHit. Data/final checks still use
  // current-cycle revocation, including FREE alongside a ready request.
  issue.valid := issued < count && valid(issuePtr) && !owner(issuePtr) &&
    (metadataReady || revoked(issuePtr))
  issue.bits.key.slot := issuePtr
  issue.bits.key.index := index(issuePtr)
  issue.bits.request := requests(issuePtr)
  issue.bits.dbte := Mux(noMetadata, 0.U,
    Mux(state(issuePtr) === readyFill, refillData(issuePtr), hitData(issuePtr)))
  when(issue.fire) { issuePtr := issuePtr + 1.U }
  when(retire.valid) {
    assert(issued =/= 0.U && valid(head) && !owner(head))
    assert(retire.bits.slot === head && retire.bits.index === index(head))
    valid(head) := false.B
    head := head + 1.U
  }
  when(issue.fire =/= retire.valid) {
    issued := Mux(issue.fire, issued + 1.U, issued - 1.U)
  }
  // Ingress depends only on registered occupancy, not Output's late retire
  // decision. A full ring resumes ingress the cycle after a slot is released.
  in.ready := count =/= n.U
  when(in.fire) {
    valid(tail) := true.B
    requests(tail) := in.bits
    // Initialize revocation for the newly accepted identity.
    revoked(tail) := !in.bits.bypass && free_window.revokes(in.bits.axi_a.addr(63, 48))
    // Bypass and index zero never acquire metadata.
    state(tail) := Mux(in.bits.bypass || in.bits.axi_a.addr(63, 48) === 0.U, readyHit, needLookup)
    tail := tail + 1.U
  }
  when(in.fire =/= retire.valid) {
    count := Mux(in.fire, count + 1.U, count - 1.U)
  }
  assert(count <= n.U)
  occupancy := count
  issued_count := issued
  head_wait := issued < count && !issue.valid
  assert(issued <= count && issued <= 3.U)
  assert(issuePtr === (head + issued)(p - 1, 0))
}
