"""Rules, templates and ignore rules must actually be enforceable."""
from __future__ import annotations

import contextlib
import io
import shutil
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import validate_kb

ROOT = Path(__file__).resolve().parents[1]


class RuleContractTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory(prefix='kb-rules-')
        self.root = Path(self.temp.name) / 'repo'
        shutil.copytree(ROOT, self.root, ignore=shutil.ignore_patterns('.git', '.session_tmps', '__pycache__'))

    def tearDown(self) -> None:
        self.temp.cleanup()

    def result(self) -> int:
        with patch.object(validate_kb, 'ROOT', self.root), contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            return validate_kb.main()

    def test_current_rules_pass(self) -> None:
        self.assertEqual(self.result(), 0)

    def test_thin_rule_fails(self) -> None:
        (self.root / '.ai/rules/learning-mode.md').write_text('# learning-mode\n\n随便写点。\n', encoding='utf-8')
        self.assertEqual(self.result(), 1)

    def test_missing_prompt_fails(self) -> None:
        (self.root / '.ai/prompts/review-knowledge.md').unlink()
        self.assertEqual(self.result(), 1)

    def test_missing_gitattributes_fails(self) -> None:
        (self.root / '.gitattributes').unlink()
        self.assertEqual(self.result(), 1)

    def test_gitignore_missing_artifact_fails(self) -> None:
        path = self.root / '.gitignore'
        path.write_text(path.read_text(encoding='utf-8-sig').replace('*.hprof\n', ''), encoding='utf-8')
        self.assertEqual(self.result(), 1)

    def test_missing_ci_workflow_fails(self) -> None:
        (self.root / '.github/workflows/knowledge-base.yml').unlink()
        self.assertEqual(self.result(), 1)

    def test_unknown_topic_id_in_rule_fails(self) -> None:
        path = self.root / '.ai/rules/review-mode.md'
        path.write_text(path.read_text(encoding='utf-8-sig') + '\n参见 `not-a-real-topic-x`。\n', encoding='utf-8')
        self.assertEqual(self.result(), 1)

    def test_start_diagnostic_required(self) -> None:
        (self.root / '00-overview/start-diagnostic.md').unlink()
        self.assertEqual(self.result(), 1)


if __name__ == '__main__':
    unittest.main(verbosity=2)