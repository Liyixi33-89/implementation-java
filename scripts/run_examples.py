"""Compile and run registered JDK 21 examples.

结果口径（PASS / SKIP / FAIL 分开统计，互不混算）：
- PASS：真实执行且输出 `PASS <main>:` 标记（零依赖示例 = 规则/模型验证通过；带 jar 的示例 = 真实集成通过）。
- SKIP：示例自身输出 `SKIP <main>:` —— 运行环境缺依赖（本地 jar / MySQL / Redis / RocketMQ / 拓扑未启动），
  只做了离线模型或 Schema 检查。SKIP 不计入 PASS。
- FAIL：编译/运行失败、超时、或缺少 PASS 标记；退出码非 0。

带 `jars` 字段的示例依赖本地 m2 仓库（不联网下载）；jar 缺失时同样记为 SKIP。
默认退出码：无 FAIL 即 0（离线开发友好）。传 `--strict` 时任何 SKIP 也视为失败，用于「必须真实跑过」的门禁。
"""
from __future__ import annotations

import json
import os
import re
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


def classify(main: str, stdout: str) -> str:
    """按示例输出判定结果类别：SKIP（示例自报跳过）> PASS（有 PASS 标记）> FAIL。"""
    if re.search(rf'^SKIP {re.escape(main)}:', stdout, re.MULTILINE):
        return 'SKIP'
    if f'PASS {main}:' in stdout:
        return 'PASS'
    return 'FAIL'


def main() -> int:
    strict = '--strict' in sys.argv[1:]
    if not shutil.which('java') or not shutil.which('javac'):
        print('FAIL: java and javac are required on PATH. Install/configure JDK 21 explicitly.', file=sys.stderr)
        return 1
    manifest = json.loads((ROOT / 'scripts/examples.json').read_text(encoding='utf-8-sig'))
    print(run(['javac', '-version']).stdout.strip() or 'javac available')
    passed: list[str] = []
    skipped: list[str] = []
    failed: list[str] = []
    with tempfile.TemporaryDirectory(prefix='java-growth-') as folder:
        output = Path(folder)
        for example in manifest['examples']:
            main_class = example['main']
            jars, missing = resolve_jars(example)
            if missing:
                skipped.append(main_class)
                print(f'SKIP {main_class}: 缺少本地 jar: {", ".join(missing)}')
                continue
            cp = os.pathsep.join([str(output)] + jars)
            is_third_party = bool(jars)
            try:
                run(['javac', '--release', str(manifest['jdk_release']), '-encoding', 'UTF-8',
                     '-cp', cp, '-d', str(output), str(ROOT / example['path'])],
                    timeout=60 if is_third_party else 30)
                run_timeout = int(example.get('timeout_seconds', 90 if is_third_party else 30))
                result = run(['java', '-cp', cp, main_class], timeout=run_timeout)
                verdict = classify(main_class, result.stdout)
                print(result.stdout.strip())
                if verdict == 'FAIL':
                    failed.append(main_class)
                    print(f'FAIL {main_class}: 缺少 PASS/SKIP 标记')
                elif verdict == 'SKIP':
                    skipped.append(main_class)
                else:
                    passed.append(main_class)
            except (RuntimeError, subprocess.TimeoutExpired, OSError) as error:
                failed.append(main_class)
                print(f'FAIL {main_class}: {error}', file=sys.stderr)
    total = len(manifest['examples'])
    print(f'SUMMARY examples={total} PASS={len(passed)} SKIP={len(skipped)} FAIL={len(failed)}')
    if skipped:
        print('  SKIPPED (离线降级，未执行真实集成): ' + ', '.join(skipped))
    if failed:
        print('  FAILED: ' + ', '.join(failed))
    if strict and skipped:
        print('FAIL(strict): 存在 SKIP 示例，--strict 要求全部真实执行', file=sys.stderr)
        return 1
    return 1 if failed else 0


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (RuntimeError, subprocess.TimeoutExpired, OSError) as error:
        print(f'FAIL: {error}', file=sys.stderr)
        raise SystemExit(1)
