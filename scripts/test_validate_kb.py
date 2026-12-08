"""Negative samples must fail the knowledge-base gate."""
from __future__ import annotations

import contextlib
import io
import json
import shutil
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import validate_kb

ROOT = Path(__file__).resolve().parents[1]


class KnowledgeGateTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory(prefix='kb-gate-')
        self.root = Path(self.temp.name) / 'repo'
        shutil.copytree(ROOT, self.root, ignore=shutil.ignore_patterns('.git', '.session_tmps', '__pycache__'))

    def tearDown(self) -> None:
        self.temp.cleanup()

    def result(self) -> int:
        with patch.object(validate_kb, 'ROOT', self.root), contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            return validate_kb.main()

    def catalog(self) -> dict:
        return json.loads((self.root / '00-overview/topic-catalog.json').read_text(encoding='utf-8-sig'))

    def save(self, catalog: dict) -> None:
        (self.root / '00-overview/topic-catalog.json').write_text(json.dumps(catalog, ensure_ascii=False), encoding='utf-8')

    def test_current_repository_passes(self) -> None:
        self.assertEqual(self.result(), 0)

    def test_duplicate_id_fails(self) -> None:
        catalog = self.catalog()
        catalog['topics'].append(catalog['topics'][0])
        self.save(catalog)
        self.assertEqual(self.result(), 1)

    def test_unknown_prerequisite_fails(self) -> None:
        catalog = self.catalog()
        catalog['topics'][0]['prerequisites'] = ['does-not-exist']
        self.save(catalog)
        self.assertEqual(self.result(), 1)

    def test_cycle_fails(self) -> None:
        catalog = self.catalog()
        catalog['topics'][0]['prerequisites'] = [catalog['topics'][0]['id']]
        self.save(catalog)
        self.assertEqual(self.result(), 1)

    def test_completed_without_evidence_fails(self) -> None:
        path = self.root / '00-overview/learning-progress.md'
        text = path.read_text(encoding='utf-8-sig')
        path.write_text(text.replace('| java-types | not-started | L0 | - | - |',
                                     '| java-types | completed | L3 | 2026-12-08 | - |'), encoding='utf-8')
        self.assertEqual(self.result(), 1)

    def test_broken_relative_link_fails(self) -> None:
        path = self.root / 'README.md'
        path.write_text(path.read_text(encoding='utf-8-sig') + '\n[bad](missing.md)\n', encoding='utf-8')
        self.assertEqual(self.result(), 1)

    def test_missing_standard_section_fails(self) -> None:
        path = self.root / '01-java-core/syntax/java-types.md'
        path.write_text(path.read_text(encoding='utf-8-sig').replace('## 11. 验收标准', '## 11. 不完整'), encoding='utf-8')
        self.assertEqual(self.result(), 1)


if __name__ == '__main__':
    unittest.main(verbosity=2)
