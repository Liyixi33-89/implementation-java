"""Compile and run registered JDK 21 examples.

默认示例零第三方依赖；少数集成示例在 examples.json 里声明 `jars`（本地 m2 仓库相对路径）。
- 声明的 jar 都存在：加入 classpath 编译运行（真实 MySQL / RocketMQ 验证）。
- 任一 jar 缺失：不伪造结果，输出 SKIP 并按通过处理（示例本身约定输出离线 PASS 标记）。
"""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
M2 = Path.home() / '.m2' / 'repository'


def resolve_jars(example: dict) -> tuple[list[str], list[str]]:
    """返回 (可用 jar 绝对路径, 缺失 jar 相对路径)。"""
    present: list[str] = []
    missing: list[str] = []
    for rel in example.get('jars', []):
        jar = M2 / rel
        if jar.exists():
            present.append(str(jar))
        else:
            missing.append(rel)
    return present, missing


def run(command: list[str], timeout: int = 30) -> subprocess.CompletedProcess[str]:
    result = subprocess.run(command, cwd=ROOT, text=True, encoding='utf-8', errors='replace',
                            capture_output=True, timeout=timeout)
    if result.returncode != 0:
        raise RuntimeError(f'Command failed ({result.returncode}): {command}\n{result.stdout}\n{result.stderr}')
    return result


def main() -> int:
    if not shutil.which('java') or not shutil.which('javac'):
        print('FAIL: java and javac are required on PATH. Install/configure JDK 21 explicitly.', file=sys.stderr)
        return 1
    manifest = json.loads((ROOT / 'scripts/examples.json').read_text(encoding='utf-8-sig'))
    print(run(['javac', '-version']).stdout.strip() or 'javac available')
    skipped: list[str] = []
    with tempfile.TemporaryDirectory(prefix='java-growth-') as folder:
        output = Path(folder)
        for example in manifest['examples']:
            jars, missing = resolve_jars(example)
            if missing:
                skipped.append(example['main'])
                print(f'SKIP {example["main"]}: 缺少本地 jar: {", ".join(missing)}')
                continue
            cp = os.pathsep.join([str(output)] + jars)
            is_third_party = bool(jars)
            run(['javac', '--release', str(manifest['jdk_release']), '-encoding', 'UTF-8',
                 '-cp', cp, '-d', str(output), str(ROOT / example['path'])],
                timeout=60 if is_third_party else 30)
            run_timeout = int(example.get('timeout_seconds', 90 if is_third_party else 30))
            result = run(['java', '-cp', cp, example['main']], timeout=run_timeout)
            if f'PASS {example["main"]}:' not in result.stdout:
                raise RuntimeError(f'Missing PASS marker: {example["main"]}')
            print(result.stdout.strip())
    summary = f'PASS examples: {len(manifest["examples"])} registered'
    if skipped:
        summary += f' ({len(skipped)} skipped: missing local jars: {", ".join(skipped)})'
    summary += '; no learner progress changed.'
    print(summary)
    return 0


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (RuntimeError, subprocess.TimeoutExpired, OSError) as error:
        print(f'FAIL: {error}', file=sys.stderr)
        raise SystemExit(1)
