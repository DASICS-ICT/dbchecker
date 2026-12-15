"""Link a test entry point against the same PMD objects as board simpleperf."""
import json
import os
from pathlib import Path
import shlex
import subprocess
import sys

source = Path(__file__).resolve().with_suffix('.c')
build = Path(sys.argv[1]).resolve() / 'dpdk-build'
out = Path(sys.argv[2]).resolve()
runtime = out/'runtime'
runtime.mkdir(mode=0o700, exist_ok=True)
os.chdir(build)
commands = json.loads(Path('compile_commands.json').read_text())
driver, = [row for row in commands if row['file'].endswith('/ixgbe_rxtx.c')]
cc = shlex.split(driver['command'])
subprocess.run([*cc[:cc.index('-MD')], '-o', out/'pmd-rings.o', '-c', source], check=True)
commands = subprocess.check_output(['ninja', '-t', 'commands', 'examples/dpdk-simpleperf'], text=True)
link = shlex.split(commands.splitlines()[-1])
link[link.index('examples/dpdk-simpleperf')] = str(out/'pmd-rings')
obj, = [i for i, a in enumerate(link) if a.endswith('/simpleperf_simpleperf.c.o')]
link[obj] = out/'pmd-rings.o'
subprocess.run(link, check=True)
root = subprocess.check_output([cc[0], '-print-sysroot'], text=True).strip()
cpu = min(os.sched_getaffinity(0))
subprocess.run(['qemu-aarch64', '-L', root, './pmd-rings', '--no-huge', '--no-shconf',
                '--no-pci', '--no-telemetry', '--iova-mode=va', '--lcores', f'0@{cpu}', '-m', '64'],
               cwd=out, env=dict(os.environ, XDG_RUNTIME_DIR=str(runtime)), check=True, timeout=30)
