"""Compile and run registered JDK 21 examples.

结果口径（PASS / SKIP / FAIL 分开统计，互不混算）：
- PASS：真实执行且输出 `PASS <main>:` 标记（零依赖示例 = 规则/模型验证通过；带 jar 的示例 = 真实集成通过）。
- SKIP：环境依赖缺失（本地 jar / MySQL / Redis / RocketMQ / 拓扑未启动），**未执行真实集成**；
  缺 jar 时仍会尝试「无 jar 编译 + 运行示例自带的离线校验」，能跑出 SKIP/PASS 标记才算 SKIP，
  编译不过/没跑出标记的记 FAIL（不能因为缺 jar 就默认它离线校验通过）。
- FAIL：编译/运行失败、超时、或缺少 PASS/SKIP 标记；退出码非 0。

带 `jars` 字段的示例依赖本地 m2 仓库（不联网下载）；jar 缺失时按上述规则处理。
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


# 同包依赖关系（示例可能依赖同包类，而示例清单只登记入口文件；编译与离线路径都会按需补入）
SAME_PACKAGE_DEPENDENCIES = {
    '09-projects/project-03-task-platform/code/task/TaskHttpServer.java': [
        'TaskModels.java', 'TaskSchedulerApi.java', 'TaskScheduler.java', 'TaskWorker.java',
        'MysqlTaskScheduler.java'],
    '09-projects/project-03-task-platform/code/task/MysqlTaskSchedulerTest.java': [
        'TaskModels.java', 'TaskSchedulerApi.java', 'TaskScheduler.java', 'TaskWorker.java',
        'TaskHttpServer.java', 'MysqlTaskScheduler.java'],
    # 项目二 seckill 示例依赖同包模型/服务类：此前 CI Run #46 因只编译入口文件而报 SeckillModels 找不到
    '09-projects/project-02-high-concurrency-order/code/seckill/MysqlSeckillStore.java': [
        'SeckillModels.java', 'SeckillStorePort.java', 'SeckillStore.java'],
    '09-projects/project-02-high-concurrency-order/code/seckill/MysqlRegistryNodeStore.java': [
        'RegistryNodeStore.java'],
    '09-projects/project-02-high-concurrency-order/code/seckill/GatewaySecurityBoundaryDemo.java': [
        'SeckillModels.java', 'ServiceRegistry.java', 'SeckillHttpServer.java', 'SeckillGateway.java',
        'SeckillService.java', 'SeckillStorePort.java', 'SeckillStore.java', 'InMemoryStockStore.java',
        'RateLimiter.java', 'RegistryNodeStore.java', 'RegistryWatcher.java', 'FileRegistryNodeStore.java'],
    '09-projects/project-02-high-concurrency-order/code/seckill/MysqlReplicationDemo.java': ['SeckillModels.java'],
}


def sibling_sources(example: dict) -> list[str]:
    """入口文件依赖的同包源文件（显式声明，避免把依赖第三方 jar 的同包类一起拖入离线编译）。"""
    rel = example['path'].replace('\\', '/')
    folder = (ROOT / example['path']).parent
    return [str(folder / name) for name in SAME_PACKAGE_DEPENDENCIES.get(rel, [])]


def offline_try(example: dict, output: Path, missing: list[str]) -> tuple[str, str]:
    """缺 jar 时：先尝试无 jar 编译 + 运行示例自带的离线校验。

    返回 (verdict, detail)：verdict 为 'SKIP'（离线校验跑通）或 'FAIL'（编译不过/没跑出标记）。
    说明：有些示例直接 import 第三方类（如 RocketMQ），无 jar 无法编译 —— 这属于「依赖缺失无法离线校验」，
    记 SKIP 并在输出里标明，不能算 PASS。
    同包依赖（如 task.TaskHttpServer 依赖 task.TaskModels）会一起参与编译，否则单文件 javac 必然「找不到符号」。
    """
    main_class = example['main']
    try:
        run(['javac', '--release', '21', '-encoding', 'UTF-8', '-d', str(output),
             str(ROOT / example['path'])] + sibling_sources(example), timeout=60)
        cp = os.pathsep.join([str(output)] + [str(M2 / rel) for rel in example.get('jars', [])])
        result = run(['java', '-cp', cp, main_class], timeout=60)
        verdict = classify(main_class, result.stdout)
        return ('SKIP' if verdict != 'FAIL' else 'FAIL'), result.stdout.strip()
    except (RuntimeError, subprocess.TimeoutExpired, OSError) as error:
        message = str(error)
        # 无 jar 无法编译（第三方 import 缺失）：依赖缺失，记 SKIP 并明确原因
        if 'package' in message and 'does not exist' in message:
            return 'SKIP', f'无 jar 无法编译（第三方类缺失），未执行离线校验: {main_class}'
        return 'FAIL', f'离线校验失败: {message}'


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
                verdict, detail = offline_try(example, output, missing)
                print(f'{verdict} {main_class}: 缺少本地 jar: {", ".join(missing)}')
                if detail:
                    print('  ' + detail.replace('\n', '\n  '))
                if verdict == 'FAIL':
                    failed.append(main_class)
                else:
                    skipped.append(main_class)
                continue
            cp = os.pathsep.join([str(output)] + jars)
            is_third_party = bool(jars)
            try:
                run(['javac', '--release', str(manifest['jdk_release']), '-encoding', 'UTF-8',
                     '-cp', cp, '-d', str(output), str(ROOT / example['path'])] + sibling_sources(example),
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
        print('  SKIPPED (离线降级或依赖缺失，未执行真实集成): ' + ', '.join(skipped))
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
