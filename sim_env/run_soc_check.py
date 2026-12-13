#!/usr/bin/env python3
"""Run the existing Vivado AXI-VIP SoC regression with buffered-check stress tests."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--depth", type=int, default=64)
    parser.add_argument("--capacity", type=int, default=64)
    parser.add_argument("--cache", type=int, default=128,
                        help="Ordinary cache entries; 32 pinned entries are additional")
    parser.add_argument("--vivado", default="vivado")
    parser.add_argument("--reuse-bd", action="store_true",
                        help="Reuse a previously generated stress BD during testbench iteration")
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[1]
    sim = repo / "sim_env"
    dest = args.output.resolve()
    dest.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    env.update(DBCHECKER_D=str(args.depth), DBCHECKER_KMAX=str(args.capacity),
               DBCHECKER_CACHE=str(args.cache), DBCHECKER_SOC_STRESS="1",
               DBCHECKER_SOC_REUSE_BD=str(int(args.reuse_bd)))
    config = dict(depth=args.depth, capacity=args.capacity, cache=args.cache,
                  pinned_entries=32, pinned_base="0xffe0",
                  stress=True, reused_bd=args.reuse_bd, simulator="Vivado AXI VIP / XSim")
    (dest / "config.json").write_text(json.dumps(config, indent=2) + "\n")

    def run(command, cwd, log):
        print(f"Running {command[0]}; log: {dest / log}", flush=True)
        with (dest / log).open("w") as stream:
            subprocess.run(command, cwd=cwd, env=env, stdout=stream,
                           stderr=subprocess.STDOUT, check=True)

    run(["mill", "-i", "playground.runMain", "Elaborate", "--target-dir",
         str(repo / "build")], repo, "elaborate.log")
    (dest / "rtl").mkdir(exist_ok=True)
    shutil.copy2(repo / "build/DBChecker.v", dest / "rtl/DBChecker.v")
    run([args.vivado, "-mode", "batch", "-source", "run_sim.tcl", "-notrace",
         "-log", str(dest / "vivado.log"), "-journal", str(dest / "vivado.jou")],
        sim, "console.log")
    # Vivado can exit zero after a testbench $fatal. Require explicit success,
    # check the summary and reject assertion/protocol errors in the same run.
    log = (dest / "console.log").read_text()
    summary = re.search(r"Passed: (\d+), Failed: (\d+)", log)
    passed = bool(summary and int(summary[2]) == 0 and
                  "All tests completed successfully!" in log and
                  "PIPELINE SUMMARY:" in log and
                  not re.search(r"ERROR:|Error:|Fatal:|Assertion failed", log))
    lines = [line for line in log.splitlines()
             if line.startswith(("PIPELINE SUMMARY:", "RESERVATION:", "REFILL COPY:", "REFILL COMPLETE:", "ACQUISITION FREE:", "CACHE FORWARD:", "PINNED CACHE:", "CACHE CONTENTION:", "SOC PERF:", "Passed:"))]
    (dest / "results.json").write_text(json.dumps(dict(passed=passed, summary=lines), indent=2) + "\n")
    xsim = sim / "dbchecker_test/dbchecker_test.sim/sim_1/behav/xsim"
    for name in ("compile.log", "elaborate.log", "simulate.log"):
        if (xsim / name).exists():
            shutil.copy2(xsim / name, dest / ("xsim-" + name))
    if not passed:
        raise RuntimeError(f"SoC regression failed; see {dest / 'console.log'}")
    print("SoC regression passed.\n" + "\n".join(lines), flush=True)


if __name__ == "__main__":
    main()
