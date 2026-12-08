import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[1] / "review_snapshot.py"
SPEC = importlib.util.spec_from_file_location("review_snapshot", SCRIPT)
SNAPSHOT = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SNAPSHOT)


class ReviewSnapshotTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.workspace = Path(temp.name).resolve()
        self.root = self.workspace / "nova-wallet-android"
        self.root.mkdir()
        self.git("init", "-q")
        self.git("config", "user.name", "Review tests")
        self.git("config", "user.email", "reviews@example.invalid")
        self.write("Main.kt", "class Main\n")
        self.write(".gitignore", "*.debug.xml\n.env*\n")
        self.git("add", ".")
        self.git("commit", "-qm", "Initial")

    def git(self, *args, cwd=None):
        return subprocess.check_output(["git", "-C", str(cwd or self.root), *args]).decode().strip()

    def write(self, path, text, root=None):
        path = (root or self.root) / path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)

    def capture(self):
        return json.loads(json.dumps(SNAPSHOT.capture(self.workspace)))

    def test_preexisting_edits_in_same_file_keep_their_original_text(self):
        self.write("Main.kt", "class Existing\n")
        self.write("Existing.kt", "class Untouched\n")
        start = self.capture()
        self.write("Main.kt", "class TaskEdit\n")
        now = self.capture()
        self.assertEqual(SNAPSHOT.changes(start, self.workspace, current=now), {str(self.root): ["Main.kt"]})
        diff = SNAPSHOT.patch(start, self.workspace, current=now)
        self.assertIn("-class Existing\n+class TaskEdit\n", diff)
        self.assertNotIn("-class Main", diff)
        self.assertNotIn("Untouched", diff)
        first = SNAPSHOT.fingerprint(start, self.workspace, current=now)
        self.write("Main.kt", "class EditedAfterReview\n")
        self.assertNotEqual(first, SNAPSHOT.fingerprint(start, self.workspace))

    def test_staged_content_and_working_copy_both_reviewed(self):
        start = self.capture()
        self.write("Main.kt", "class Staged\n")
        self.git("add", "Main.kt")
        self.write("Main.kt", "class Working\n")
        both = SNAPSHOT.patch(start, self.workspace)
        self.assertIn("+class Staged", both)
        self.assertIn("+class Working", both)
        self.write("Main.kt", "class Main\n")
        only_staged = SNAPSHOT.patch(start, self.workspace)
        self.assertIn("+class Staged", only_staged)
        self.assertNotIn("+class Working", only_staged)

    def test_creation_deletion_ignored_files_and_documentation(self):
        start = self.capture()
        (self.root / "Main.kt").unlink()
        self.write("docs/review.md", "notes\n")
        self.write("secrets.debug.xml", "not for review")
        self.write("local.properties", "not for review")
        self.write("review.py", "print(1)\n")
        self.write(".codex/hooks.json", "{}")
        self.write(".claude/agents/reviewer.md", "Review code")
        self.write("scripts/git-hooks/pre-push", "#!/bin/sh")
        self.write("test/sample.xml", "<test/>\n")
        opened = []
        read = Path.open

        def record(file, *args, **kwargs):
            opened.append(file.name)
            return read(file, *args, **kwargs)

        with patch.object(Path, "open", record):
            now = self.capture()
        self.assertEqual(SNAPSHOT.changes(start, self.workspace, current=now),
                         {str(self.root): [".claude/agents/reviewer.md", ".codex/hooks.json", "Main.kt",
                                           "docs/review.md", "review.py", "scripts/git-hooks/pre-push", "test/sample.xml"]})
        self.assertFalse({"secrets.debug.xml", "local.properties"} & set(opened))

    def test_new_worktree_uses_its_starting_release_ref_and_committed_work(self):
        self.git("switch", "-qc", "release")
        self.write("OldRelease.kt", "class OldRelease\n")
        self.git("add", "OldRelease.kt")
        self.git("commit", "-qm", "Existing release history")
        self.git("switch", "-q", "-")
        start = self.capture()
        from_checkout = SNAPSHOT.capture(self.root)
        tree = self.workspace / "worktrees" / "android" / "task"
        self.git("worktree", "add", "-qb", "task", str(tree), "release")
        self.assertEqual(SNAPSHOT.changes(start, self.workspace), {})
        self.write("Added.kt", "class Added\n", tree)
        self.git("add", ".", cwd=tree)
        self.git("commit", "-qm", "Task code", cwd=tree)
        self.write("build.gradle.kts", "// test\n", tree)
        self.assertEqual(SNAPSHOT.changes(start, self.workspace), {str(tree): ["Added.kt", "build.gradle.kts"]})
        self.assertEqual(SNAPSHOT.changes(from_checkout, self.root), {str(tree): ["Added.kt", "build.gradle.kts"]})
        self.assertEqual(set(SNAPSHOT.capture(tree)["roots"]), {str(tree)})
        self.assertEqual(set(SNAPSHOT.capture(self.root)["roots"]), {str(self.root)})

    def test_switch_to_different_existing_base_excludes_release_history_and_preexisting_dirt(self):
        self.git("switch", "-qc", "release")
        self.write("Main.kt", "class ReleaseMain\n")
        self.write("ReleaseOnly.kt", "class ReleaseOnly\n")
        self.git("add", ".")
        self.git("commit", "-qm", "Release baseline")
        self.git("switch", "-q", "-")
        self.write("AlreadyDirty.kt", "class AlreadyDirty\n")
        self.write("Main.kt", "class OtherTask\n")
        start = self.capture()
        self.git("stash", "push", "-qm", "Old tracked change")
        self.git("switch", "-qc", "task", "release")
        self.assertEqual(SNAPSHOT.changes(start, self.workspace), {})
        self.write("Main.kt", "class TaskMain\n")
        self.git("commit", "-qam", "Task on release branch")
        self.write("AlreadyDirty.kt", "class TaskEdit\n")
        diff = SNAPSHOT.patch(start, self.workspace)
        self.assertIn("-class ReleaseMain\n+class TaskMain", diff)
        self.assertIn("-class AlreadyDirty\n+class TaskEdit", diff)
        self.assertNotIn("class OtherTask", diff)
        self.assertNotIn("ReleaseOnly", diff)

    def test_committed_work_and_staging_preexisting_file(self):
        self.write("Existing.kt", "class Existing\n")
        start = self.capture()
        self.git("add", "Existing.kt")
        self.assertEqual(SNAPSHOT.changes(start, self.workspace), {})
        self.git("commit", "-qm", "Save preexisting edits")
        self.write("Main.kt", "class Changed\n")
        self.git("commit", "-qam", "Task code")
        self.assertEqual(SNAPSHOT.changes(start, self.workspace), {str(self.root): ["Main.kt"]})

    def test_commit_is_visible_even_when_later_staged_content_restores_the_baseline(self):
        start = self.capture()
        self.write("Main.kt", "class Committed\n")
        self.git("commit", "-qam", "Task code")
        self.write("Main.kt", "class Main\n")
        self.git("add", "Main.kt")
        self.assertEqual(SNAPSHOT.changes(start, self.workspace), {str(self.root): ["Main.kt"]})
        self.assertIn("+class Committed", SNAPSHOT.patch(start, self.workspace))

    def test_unrelated_checkout_is_outside_scope(self):
        unrelated = self.workspace / "nova-wallet-ios"
        unrelated.mkdir()
        self.git("init", "-q", cwd=unrelated)
        self.write("Main.kt", "unrelated", unrelated)
        self.assertEqual(SNAPSHOT.capture(unrelated)["roots"], {})
        self.assertEqual(set(self.capture()["roots"]), {str(self.root)})
