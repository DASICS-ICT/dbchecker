"""Run the reference model and replay it against the actual AXI wrapper."""
from pathlib import Path
import argparse
import os
import subprocess
import sys

here = Path(__file__).resolve().parent
repo = here.parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--platform', action='store_true', help='use the S00=0 and S01=1 platform map')
parser.add_argument('--pmd', type=Path, help='directory containing ixgbe_offloading_ctrl.h')
args = parser.parse_args()
flags = ['-DDEVICE=0'] if args.platform else []
if args.pmd:
    flags += ['-DPMD_ABI', '-I' + str(args.pmd.resolve())]
variant = 'offloading' if args.platform else 'offloading-test'
out = repo / 'out' / variant
out.mkdir(exist_ok=True, parents=True)


def run(*args, **kwargs):
    subprocess.run(args, cwd=repo, check=True, **kwargs)


run(sys.executable, '-B', here/'test_model.py', '-v')
vectors = out/'vectors.txt'
with vectors.open('w') as f:
    run(sys.executable, '-B', here/'model.py', stdout=f)
run('mill', '-i', 'playground.runMain', 'Elaborate', '--target-dir', out,
    env=dict(os.environ, DBCHECKER_VARIANT=variant))
run('verilator', '--cc', '--exe', '--build', '--assert', '--timescale', '10ns/1ns',
    '--top-module', 'dbchecker_wrapper', '--Mdir', out/'obj', '-j', '8',
    *(['-CFLAGS', ' '.join(flags)] if flags else []),
    out/'DBChecker.v', 'playground/src/dbchecker_wrapper.v', here/'axi.cpp')
run(out/'obj/Vdbchecker_wrapper', vectors)
