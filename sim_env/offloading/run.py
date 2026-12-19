"""Run the reference model and replay it against the actual AXI wrapper."""
from pathlib import Path
import argparse
import hashlib
import os
import subprocess
import sys

here = Path(__file__).resolve().parent
repo = here.parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--platform', action='store_true', help='use the S00=0 and S01=1 platform map')
driver = parser.add_mutually_exclusive_group()
driver.add_argument('--arm-board', type=Path, help='use a built board directory for ARM64 PMD ring replay')
driver.add_argument('--pmd', type=Path, help='directory containing ixgbe_offloading_ctrl.h')
args = parser.parse_args()
flags = ['-DDEVICE=0'] if args.platform else []
if args.arm_board:
    args.pmd = args.arm_board / 'dpdk-src/drivers/net/intel/ixgbe'
variant = 'offloading' if args.platform else 'offloading-test'
out = repo / 'out' / variant
out.mkdir(exist_ok=True, parents=True)
obj = out/'obj'
if args.pmd:
    # Make does not track changes to -CFLAGS. Never reuse a standalone
    # executable or an object built with a different PMD header.
    header = (args.pmd / 'ixgbe_offloading_ctrl.h').read_bytes()
    obj = out / ('obj-pmd-' + hashlib.sha256(header).hexdigest()[:16])
    flags += ['-DPMD_ABI', '-I' + str(args.pmd.resolve())]


def run(*args, **kwargs):
    subprocess.run(args, cwd=repo, check=True, **kwargs)


run(sys.executable, '-B', here/'test_model.py', '-v')
vectors = out/'vectors.txt'
with vectors.open('w') as f:
    run(sys.executable, '-B', here/'model.py', stdout=f)
run('mill', '-i', 'playground.runMain', 'Elaborate', '--target-dir', out,
    env=dict(os.environ, DBCHECKER_VARIANT=variant))
run('verilator', '--cc', '--exe', '--build', '--assert', '--timescale', '10ns/1ns',
    '--top-module', 'dbchecker_wrapper', '--Mdir', obj, '-j', '8',
    *(['-CFLAGS', ' '.join(flags)] if flags else []),
    out/'DBChecker.v', 'playground/src/dbchecker_wrapper.v', here/'axi.cpp')
inputs = [vectors]
if args.arm_board:
    run(sys.executable, '-B', here/'pmd_rings.py', args.arm_board.resolve(), out)
    inputs.append(out/'pmd-rings.bin')
run(obj/'Vdbchecker_wrapper', *inputs)

# These isolated negative tests must fail on the named contract, never
# on a generic timeout or an unrelated assertion.
for case, contract in [('early', 'memory R'), ('late', 'memory R'), ('rid', 'memory R'),
                       ('bid', 'memory B'), ('wlast', 'bridge WLAST')]:
    result = subprocess.run([obj/'Vdbchecker_wrapper', '--contract', case],
                            cwd=out, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if not result.returncode or f'Assertion failed: {contract} contract' not in result.stdout:
        raise RuntimeError(f'{case}: expected {contract} assertion, got {result.stdout}')
    print('PASS contract assertion:', case)
