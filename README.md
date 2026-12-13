DASICS Bus Checker
=======================
This is the DASICS Bus Checker (DBChecker) developed by Gwins7.

Referred repo: [chisel3-axi](https://github.com/nhynes/chisel3-axi).

## Pipelined buffered checking (outstanding-refill)

The address path contains a fixed request ring, independent cache/refill engines,
three elastic Fetch/Range/Check stages, and separate AR/AW output registers.
Issue retains the ring slot; Output's input handshake retires it. Ingress ready
depends only on registered occupancy. A full Ring resumes ingress the cycle
after a retirement; it no longer borrows same-cycle retirement space. Requests and
metadata copies remain in Reg/LUTRAM storage. The metadata cache uses synchronous
memory. External AXI ports and the 128-bit DBTE layout are unchanged.

An exact-index FREE permanently revokes matching uncommitted requests, including
matching arrivals during the FREE window. Output applies the latest revocation
before accepting a result. Refill now saves its private Ring copy as soon as
the returned head is available, independently of FREE/cache acceptance. Only
the registered completion ends Ring ownership one cycle later; copying alone
never permits issue. Bus credit still releases on the original Refill done. The completion
packet carries key/status/used_credit, with data on a separate copy interface.
Queued metadata work is cancelled without consuming a
bus credit; already presented AXI reads complete and drain before releasing their
owners. Revoked requests report an invalid-metadata error without retrying.
Already committed output addresses remain stable. `clear_all` is cache maintenance
performed after stopping and draining traffic.

Lookup/refill candidate eligibility uses valid, sticky revoked and acquisition
state only. Enqueue already sends bypass/index-zero requests to readyHit;
per-slot simulation assertions check this invariant without putting address
comparisons back on the arbitration path. Same-cycle FREE is checked
one cycle after reserving a slot and can cancel it locally. Each scheduler has
a pending slot/valid register; reserved slots cannot issue or retire. Normal
replacement uses engine ready, without feeding cancellation into arbitration.
Unfinished revoked requests wait for registered revocation before issue; final
error checks still include same-cycle FREE. Ring owns
this admission check; Cache ready only reflects availability and clear-all
maintenance. Lookup completion and cache fill still use the latest revocation.
Forwarding data and tag copies are captured on every accepted fill; only the
one-bit forwarding flag depends on lookup/read-write collision detection.

MMIO signature `0x7c` is `BC12` (`0x42433132`). Counter `0x50` counts Output
retirements; `0x60` counts cycles with at least one cancelled acquisition completion.
It no longer counts retries. Default parameters are D=64, Kmax=64, ordinary
cache=128 plus 32 pinned entries, with initial runtime K=32.

Indices `0xFFE0..0xFFFF` map one-to-one to the pinned bank; all other nonzero
indices use the ordinary direct-mapped bank. Each bank has its own valid bits
and data memory. Only ordinary entries need tags. The first pinned access still
refills; ordinary fills cannot evict it, while FREE, clear-all and reset can
invalidate it. NC metadata never installs in either bank. Forwarding requires
both the same bank and the same row. Software allocation-pool changes are not
included: queue registration must eventually use the reserved range to benefit.

## Simulation: run the SoC first

The primary regression extends the existing `dbchecker_sim_tb.sv` and
`dbchecker_test.tcl` SoC: two DMA master VIPs, AXI-Lite control, input/output
interconnects, and a shared downstream VIP memory for DMA and metadata reads.
`dbchecker_pipeline_tests.svh` adds ownership/credit and revocation scoreboards,
stage/address stability checks, concurrent traffic and throughput measurements.

With Mill, Vivado 2020.2 and its AXI VIP installed:

```sh
python3 sim_env/run_soc_check.py --output /tmp/dbchecker-soc-review
```

Use `--depth`, `--capacity`, and `--cache` to change elaboration parameters.
`--cache` controls ordinary entries only; the additional pinned bank is fixed at 32.
The runner creates the Vivado project if needed and enables the supported
performance strategy on the input interconnect (four accepted transactions per
input/direction, eight issued per direction). The original downstream
interconnect remains in place. Logs, generated RTL, configuration and results
are saved in the output directory. Runs share the local Vivado project and must
be serialized. `--reuse-bd` reuses an already generated stress block design when
iterating on the testbench.

The SoC limits prevent filling all physical D/K slots or isolating checker
throughput from shared-memory arbitration; AXI VIP also rejects malformed AXI
stimulus. A targeted Verilator supplement covers only these cases:

```sh
python3 sim_env/run_buffered_check.py --output /tmp/dbchecker-supplement
```

The supplement requires Verilator and a C++17 compiler. It is not a substitute
for the SoC regression. Both runners elaborate directly without the `make`
Verilog target's implicit git commit.

Before the acquisition-admission optimization, SoC runs passed 35 checks each for D/Kmax/cache configurations
64/64/4096, 32/32/1024 and 128/64/4096. The three supplemental functional groups
also passed for each configuration. In the isolated 30-cycle metadata-response
model, D=64/128 sustained one request per cycle at K>=32; D=32 sustained 0.8
for NC traffic. All configurations sustained one per cycle with a warm cache.

After the admission and forwarding-copy optimizations, the previous 4096-entry configuration
passed 37 SoC checks (7,802 requests), including FREE/DMA races and same-row cache
read/write collisions with matching and different tags. SoC throughput stayed
unchanged. The parameter-variant and isolated-throughput results above precede
the latest forwarding-copy change; this iteration used the SoC regression.

## Timing and remaining integration work

The 128+32 prototype passes 40 SoC checks, including all pinned rows surviving
ordinary replacements, FREE/reuse/cancellation, clear-all, NC, and simultaneous
accesses to both banks. Directed ordinary aliases still thrash: 32 accesses
produce 32 refills, versus two cold refills for two distinct rows. This is
functional coverage, not a measured application miss rate.

The Ring now reserves lookup/refill candidates one cycle before sending them.
This adds one acquisition cycle for hits and two for misses. The latest SoC run
passes all 40 checks: 11,275 requests accepted, issued and retired, with 13
lookup and eight refill local cancellations and 13 reservation/FREE coincidences.
The forwarding collision sweep was expanded to cover offsets 0..31 for both
same-index and different-index cases after the added acquisition latency.

A new SystemVerilog supplement, `sim_env/ring_reservation_tb.sv`, directly stalls
the two Ring consumers, verifies cancellation/resumption and same-cycle FREE,
and passes 32 consecutive lookup dispatches. These stalls are not naturally
reachable in the SoC's full-depth refill FIFO. The existing top-level supplement
also passes all three functional groups, including 64 physical outstanding reads.
In its isolated 30-cycle response model, warm cache and NC at K>=32 both sustain
one output request per cycle over 10,000 cycles.

The latest copy/completion split passes all 40 SoC checks again, with all existing
summary counters unchanged. There are 4,913 private-copy writes, including 23
revoked requests. `sim_env/refill_copy_tb.sv` connects the real Ring and Refill
with controlled cache acceptance, covering repeated copies before completion,
FREE, copying A while cancelling queued B, NC and invalid-response normalization.
Both SV tests and the existing top-level supplement pass; the latter's functional
and throughput results are identical to the reservation-stage version.

Ring now registers each narrow refill completion for one cycle before changing
slot state. Credit releases on the original done; ownership remains pinned until
the delayed notification is applied. A new FREE in this interval still revokes
the request. Refill latency increases by one cycle; one completion per cycle
remains supported.

All 40 SoC checks pass: 11,275 requests drained, with 4,926 raw and applied
completions. Five notification applications overlap FREE windows. Traffic phase
and some coverage/window counts differ from the preceding version. The Ring SV
test verifies 32 consecutive refill completions as well as full-ring recovery;
the real Ring+Refill SV verifies FREE after credit release. Both pass. Existing
top-level malformed/full-capacity/throughput tests also pass with identical
results; warm-cache and NC K>=32 sustain one output per cycle in the isolated
30-cycle metadata-response model.

Default-configuration out-of-context synthesis for `xczu19eg-ffvc1760-2-e`
now uses 8,365 LUTs and 10,399 FFs (previous: 8,369 / 10,392). LUTRAM remains
612 and RAMB36 remains two. **The 4 ns synthesis constraint passes:** WNS
+0.485 ns (previous -0.047), TNS zero (previous -0.385), with zero failing
endpoints (previous 13). Completion-register capture slack is +0.985 ns.
These are synthesis estimates; placement/routing and board timing are not yet
validated, and this iteration did not rerun the D=32/128 parameter variants.

FREE write acknowledgement still precedes cache FREE completion; aligning those
completion events remains deferred. NC memory-valid TOCTOU handling, Ring BRAM
migration and software allocation of pinned indices are outside this iteration.

The enclosing `mpsoc-dev/docs/` directory contains the architecture, implementation
task book, `dbchecker-pipelined-check-implementation-results.md` and the latest
`dbchecker-ring-completion-register.md` (including reproducible commands
and the measured timing/area tradeoff). The preceding candidate optimization is recorded in
`dbchecker-candidate-state-optimization.md`. The 128+32 implementation is recorded
in `dbchecker-small-cache-pinned-prototype.md`. The earlier forwarding optimization
is recorded in `dbchecker-cache-forwarding-optimization.md`. Workspace
reports are separate from this repository; the v1 implementation remains in git
history at `9ef1810`.
