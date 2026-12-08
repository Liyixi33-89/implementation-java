"""Validate navigation, topic metadata, prerequisites and learner evidence offline."""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path
from urllib.parse import unquote

ROOT = Path(__file__).resolve().parents[1]
STATES = {'not-started', 'learning', 'practicing', 'reviewing', 'completed'}
SECTIONS = ['学习目标', '前置知识', '核心概念', '底层原理', '执行流程', '代码示例',
            '实战练习', '常见问题', '性能与风险', '面试问题', '验收标准', '参考资料']
IGNORED = {'.git', '.session_tmps', '__pycache__'}
REQUIRED_METADATA = {'title', 'id', 'category', 'level', 'content_status', 'verification',
                     'priority', 'prerequisites', 'tags', 'estimated_hours'}
GRADES = {f'L{i}' for i in range(5)}
RULES = ['documentation.md', 'code-style.md', 'learning-mode.md', 'review-mode.md']
PROMPTS = ['explain-topic.md', 'generate-example.md', 'generate-exercise.md', 'review-knowledge.md']
TEMPLATES = ['knowledge-template.md', 'project-template.md', 'review-template.md']
GITIGNORE_ENTRIES = ['*.class', '*.hprof', '__pycache__/', '.session_tmps/', 'target/']


def metadata(text: str) -> dict[str, str]:
    match = re.match(r'\A---\n(.*?)\n---\n', text, re.S)
    if not match:
        raise ValueError('missing front matter')
    return dict(line.split(':', 1) for line in match.group(1).splitlines() if ':' in line)


def main() -> int:
    errors: list[str] = []
    catalog = json.loads((ROOT / '00-overview/topic-catalog.json').read_text(encoding='utf-8-sig'))
    items = catalog['topics']
    index = {item['id']: item for item in items}
    if len(index) != len(items):
        errors.append('duplicate topic IDs')
    paths = [item['path'] for item in items]
    if len(paths) != len(set(paths)):
        errors.append('duplicate canonical topic paths')
    seen: set[str] = set()
    active: set[str] = set()

    def visit(ident: str) -> None:
        if ident in active:
            errors.append(f'prerequisite cycle: {ident}')
            return
        if ident in seen:
            return
        active.add(ident)
        for dependency in index[ident]['prerequisites']:
            if dependency not in index:
                errors.append(f'{ident}: unknown prerequisite {dependency}')
            else:
                visit(dependency)
        active.remove(ident)
        seen.add(ident)

    manifest = json.loads((ROOT / 'scripts/examples.json').read_text(encoding='utf-8-sig'))
    runnable = {example.get('topic') for example in manifest['examples']}
    authored = 0
    for item in items:
        ident = item['id']
        visit(ident)
        directory = ROOT / item['directory']
        module = ROOT / Path(item['directory']).parts[0] / 'README.md'
        child = directory / 'README.md'
        if not child.exists() or not module.exists():
            errors.append(f'{ident}: missing module/child README')
        elif ident not in module.read_text(encoding='utf-8-sig') or ident not in child.read_text(encoding='utf-8-sig'):
            errors.append(f'{ident}: topic absent from index')
        path = ROOT / item['path']
        if item['content_status'] == 'planned':
            if path.exists():
                errors.append(f'{ident}: planned but body exists')
            continue
        if not path.exists():
            errors.append(f'{ident}: authored body missing')
            continue
        authored += 1
        text = path.read_text(encoding='utf-8-sig')
        try:
            meta = {key: value.strip() for key, value in metadata(text).items()}
            missing = REQUIRED_METADATA - meta.keys()
            if missing:
                errors.append(f'{ident}: missing metadata {sorted(missing)}')
            if meta.get('id') != ident or meta.get('category') != Path(item['directory']).parts[0].split('-', 1)[1]:
                errors.append(f'{ident}: ID/category mismatch')
            if meta.get('content_status') not in {'draft', 'reviewed'} or meta.get('content_status') != item['content_status']:
                errors.append(f'{ident}: content status mismatch')
            if meta.get('verification') not in {'unverified', 'verified'}:
                errors.append(f'{ident}: invalid verification')
            if json.loads(meta.get('prerequisites', '[]')) != item['prerequisites']:
                errors.append(f'{ident}: prerequisite metadata mismatch')
            if meta.get('verification') == 'verified' and ident not in runnable:
                errors.append(f'{ident}: verified without runnable example')
            if 'status' in meta:
                errors.append(f'{ident}: personal status duplicated in topic')
        except (ValueError, TypeError) as error:
            errors.append(f'{ident}: {error}')
        headings = re.findall(r'^## (\d+)\. (.+)$', text, re.M)
        if headings != [(str(number), name) for number, name in enumerate(SECTIONS, 1)]:
            errors.append(f'{ident}: expected twelve standard sections')

    progress = (ROOT / '00-overview/learning-progress.md').read_text(encoding='utf-8-sig')
    rows = {}
    for line in progress.splitlines():
        cells = [cell.strip() for cell in line.strip().split('|')[1:-1]]
        if len(cells) != 5 or cells[0] not in index:
            continue
        ident, state, grade, date, evidence = cells
        if ident in rows:
            errors.append(f'{ident}: duplicate progress row')
        rows[ident] = cells
        if state not in STATES or grade not in {f'L{i}' for i in range(5)}:
            errors.append(f'{ident}: invalid progress state/grade')
        if state == 'completed':
            if int(grade[1]) < int(index[ident]['target'][1]):
                errors.append(f'{ident}: completed below target grade')
            evidence_path = ROOT / evidence
            if evidence == '-' or not evidence_path.is_file() or date == '-':
                errors.append(f'{ident}: completed without dated evidence')
            if index[ident]['content_status'] == 'planned':
                errors.append(f'{ident}: completed with no knowledge body')
    if set(rows) != set(index):
        errors.append('progress IDs do not match catalog')
    for name in RULES:
        path = ROOT / '.ai/rules' / name
        if not path.is_file() or len(path.read_text(encoding='utf-8-sig').strip()) < 400:
            errors.append(f'rule too thin or missing: {name}')
    for name in PROMPTS:
        path = ROOT / '.ai/prompts' / name
        if not path.is_file() or len(path.read_text(encoding='utf-8-sig').strip()) < 400:
            errors.append(f'prompt too thin or missing: {name}')
    for name in TEMPLATES:
        if not (ROOT / '.ai/templates' / name).is_file():
            errors.append(f'missing template: {name}')
    for name in ['AGENTS.md', '.gitattributes', '.github/workflows/knowledge-base.yml',
                 '00-overview/start-diagnostic.md']:
        if not (ROOT / name).is_file():
            errors.append(f'missing required file: {name}')
    ignore = ROOT / '.gitignore'
    if not ignore.is_file():
        errors.append('missing .gitignore')
    else:
        lines = {line.strip() for line in ignore.read_text(encoding='utf-8-sig').splitlines()}
        for entry in GITIGNORE_ENTRIES:
            if entry not in lines:
                errors.append(f'.gitignore missing {entry}')
    catalog_ids = set(index)
    categories = {Path(item['directory']).parts[0].split('-', 1)[1] for item in items}
    for name in RULES + PROMPTS + TEMPLATES:
        folder = 'rules' if name in RULES else 'prompts' if name in PROMPTS else 'templates'
        path = ROOT / '.ai' / folder / name
        if not path.is_file():
            continue
        text = path.read_text(encoding='utf-8-sig')
        for ident in re.findall(r'`([a-z][a-z0-9]*(?:-[a-z0-9]+)+)`', text):
            if ident in categories or ident in {'not-started', 'reviewing', 'practicing'}:
                continue
            if ident not in catalog_ids:
                errors.append(f'{name}: references unknown ID {ident}')

    checked = 0
    for path in ROOT.rglob('*.md'):
        if any(part in IGNORED for part in path.relative_to(ROOT).parts):
            continue
        text = path.read_text(encoding='utf-8-sig')
        body = re.sub(r'```[^\n]*\n.*?```', '', text, flags=re.S)
        if text.count('```') % 2:
            errors.append(f'{path.relative_to(ROOT)}: unbalanced code fence')
        if path.relative_to(ROOT).parts[0] == 'docs':
            # Historical drafts are retained, not silently rewritten.
            continue
        checked += 1
        for destination in re.findall(r'\]\(([^)\n]+)\)', body):
            destination = destination.strip().split(' "')[0]
            if destination.startswith(('https:', 'http:', 'mailto:', '#')):
                continue
            local = unquote(destination.split('#', 1)[0])
            if not local or not (path.parent / local).exists():
                errors.append(f'{path.relative_to(ROOT)}: broken link {destination}')
        table_width = None
        for line in body.splitlines():
            if not line.startswith('|'):
                table_width = None
                continue
            width = len(re.split(r'(?<!\\)\|', line))
            if table_width is not None and width != table_width:
                errors.append(f'{path.relative_to(ROOT)}: inconsistent table columns')
            table_width = width

    registered = set()
    for example in manifest['examples']:
        path = ROOT / example['path']
        registered.add(path.resolve())
        if not path.exists():
            errors.append(f'missing example {example["path"]}')
        if example.get('topic') and example['topic'] not in index:
            errors.append(f'unknown example topic {example["topic"]}')
    java_files = {path.resolve() for path in ROOT.rglob('*.java')
                  if not any(part in IGNORED for part in path.relative_to(ROOT).parts)}
    if java_files != registered:
        errors.append('Java source files and examples manifest differ')
    if errors:
        print('\n'.join(f'FAIL: {error}' for error in errors), file=sys.stderr)
        return 1
    print(f'PASS knowledge base: {len(items)} topics ({authored} bodies, {len(items) - authored} planned), '
          f'{len(rows)} progress rows, {checked} Markdown files, {len(registered)} examples.')
    print('External URLs not fetched; historical docs retained outside current semantic validation.')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
