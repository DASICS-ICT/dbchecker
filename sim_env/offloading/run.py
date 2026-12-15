"""Run the reference model and replay it against the actual AXI wrapper."""
from pathlib import Path
import os
import subprocess
import sys

here = Path(__file__).resolve().parent
repo = here.parents[1]
out = repo / 'out/offloading'
out.mkdir(exist_ok=True, parents=True)


def run(*args, **kwargs):
    subprocess.run(args, cwd=repo, check=True, **kwargs)


run(sys.executable, '-B', here/'test_model.py', '-v')
vectors = out/'vectors.txt'
with vectors.open('w') as f:
    run(sys.executable, '-B', here/'model.py', stdout=f)
run('mill', '-i', 'playground.runMain', 'Elaborate', '--target-dir', out,
    env=dict(os.environ, DBCHECKER_VARIANT='offloading-test'))
run('verilator', '--cc', '--exe', '--build', '--assert', '--timescale', '10ns/1ns',
    '--top-module', 'dbchecker_wrapper', '--Mdir', out/'obj', '-j', '8',
    out/'DBChecker.v', 'playground/src/dbchecker_wrapper.v', here/'axi.cpp')
run(out/'obj/Vdbchecker_wrapper', vectors)
