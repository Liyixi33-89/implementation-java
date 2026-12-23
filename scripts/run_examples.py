"""Compile and run registered zero-dependency JDK 21 examples."""
from __future__ import annotations

import json
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def run(command: list[str]) -> subprocess.CompletedProcess[str]:
    result = subprocess.run(command, cwd=ROOT, text=True, encoding='utf-8', errors='replace',
                            capture_output=True, timeout=30)
    if result.returncode != 0:
        raise RuntimeError(f'Command failed ({result.returncode}): {command}\n{result.stdout}\n{result.stderr}')
    return result


def main() -> int:
    if not shutil.which('java') or not shutil.which('javac'):
        print('FAIL: java and javac are required on PATH. Install/configure JDK 21 explicitly.', file=sys.stderr)
        return 1
    manifest = json.loads((ROOT / 'scripts/examples.json').read_text(encoding='utf-8-sig'))
    print(run(['javac', '-version']).stdout.strip() or 'javac available')
    with tempfile.TemporaryDirectory(prefix='java-growth-') as folder:
        output = Path(folder)
        for example in manifest['examples']:
            run(['javac', '--release', str(manifest['jdk_release']), '-encoding', 'UTF-8',
                 '-cp', str(output), '-d', str(output), str(ROOT / example['path'])])
            result = run(['java', '-cp', str(output), example['main']])
            if f'PASS {example["main"]}:' not in result.stdout:
                raise RuntimeError(f'Missing PASS marker: {example["main"]}')
            print(result.stdout.strip())
    print(f'PASS examples: {len(manifest["examples"])} compiled and executed; no learner progress changed.')
    return 0


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (RuntimeError, subprocess.TimeoutExpired, OSError) as error:
        print(f'FAIL: {error}', file=sys.stderr)
        raise SystemExit(1)
