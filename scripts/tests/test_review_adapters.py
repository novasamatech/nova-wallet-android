"""Run the distributed client hook commands from checkout and Workspace roots."""

import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from install_workspace_review import ROOT, install


class ReviewAdaptersTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix="Nova Review ")
        self.addCleanup(directory.cleanup)
        self.workspace = Path(directory.name).resolve()
        self.repo = self.workspace / "nova-wallet-android"
        subprocess.run(["git", "init", "-q", str(self.repo)], check=True)

    def test_workspace_install_preserves_existing_settings_and_can_be_checked(self):
        settings = self.workspace / ".claude/settings.json"
        settings.parent.mkdir()
        local_hook = {"hooks": [{"type": "command", "command": "local-review"}]}
        settings.write_text(json.dumps({"hooks": {"Stop": [local_hook]}, "language": "russian"}))
        (self.workspace / "AGENTS.md").write_text("# Workspace rules\n")
        install(self.workspace)
        self.assertEqual([], install(self.workspace, check=True))
        self.assertEqual([], install(self.workspace))
        self.assertTrue((self.workspace / "AGENTS.md").read_text().startswith("# Workspace rules\n"))
        self.assertEqual("russian", json.loads(settings.read_text())["language"])
        self.assertEqual(local_hook, json.loads(settings.read_text())["hooks"]["Stop"][0])
        guides = self.workspace / ".nova-wallet-review"
        workflow = (guides / "workflow.md").read_text()
        for target in re.findall(r"\]\(([^)]+)\)", workflow):
            name, _, anchor = target.partition("#")
            topic = (guides / name).read_text()
            if anchor:
                headings = re.findall(r"^## (.+)$", topic, re.M)
                self.assertIn(anchor, [title.lower().replace(" ", "-") for title in headings])
        self.assertIn("](../nova-wallet-android/common/", (guides / "ui.md").read_text())
        reviewer = self.workspace / ".claude/agents/code_reviewer.md"
        reviewer.write_text("User's modified reviewer")
        with self.assertRaisesRegex(ValueError, "Existing local file differs"):
            install(self.workspace)
        self.assertEqual("User's modified reviewer", reviewer.read_text())

    def test_actual_hook_commands_at_both_entry_points(self):
        install(self.workspace)
        for path in (".codex/hooks.json", ".claude/settings.json",
                     "scripts/task_review_gate.py", "scripts/review_snapshot.py"):
            target = self.repo / path
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / path, target)
        for cwd in (self.workspace, self.repo):
            for client, config in (("claude", ".claude/settings.json"), ("codex", ".codex/hooks.json")):
                with self.subTest(cwd=cwd, client=client):
                    hooks = json.loads((cwd / config).read_text())["hooks"]
                    session = cwd.name + client

                    def send(name, **fields):
                        event = dict(hook_event_name=name, session_id=session, cwd=str(cwd), **fields)
                        command = hooks[name][0]["hooks"][0]["command"]
                        result = subprocess.run(command, shell=True, cwd=cwd, input=json.dumps(event),
                                                env={**os.environ, "CLAUDE_PROJECT_DIR": str(cwd),
                                                     "XDG_CACHE_HOME": str(self.workspace / "cache")},
                                                text=True, capture_output=True, check=True)
                        return json.loads(result.stdout)

                    send("UserPromptSubmit", prompt="Rename a property and add a caller.")
                    for worker in ("one", "two"):
                        send("SubagentStart", agent_id=worker, agent_type="worker")
                        (self.repo / (worker + ".kt")).write_text("val updated = " + repr(session))
                        send("SubagentStop", agent_id=worker, agent_type="worker")
                    answer = "Validator review\nPASS. Checked names and callers.\nInstruction updates\nAlready covered."
                    self.assertEqual("block", send("Stop", last_assistant_message=answer)["decision"])
                    reviewer = dict(agent_id="reviewer", agent_type="code_reviewer")
                    context = send("SubagentStart", **reviewer)["hookSpecificOutput"]["additionalContext"]
                    self.assertIn("two.kt", context)
                    token = re.search(r"NOVA-REVIEW (\w+) PASS", context)[1]
                    send("SubagentStop", **reviewer, last_assistant_message=f"Checked both calls.\nNOVA-REVIEW {token} PASS")
                    self.assertEqual({}, send("Stop", last_assistant_message=answer))
                    send("UserPromptSubmit", prompt="Explain what this does.")
                    self.assertEqual({}, send("Stop", last_assistant_message="Explanation."))

    def test_loaded_checkout_hooks_survive_switch_to_branch_without_adapters(self):
        install(self.workspace)
        def git(*args):
            return subprocess.check_output(["git", "-C", str(self.repo), "-c", "user.name=Test",
                                            "-c", "user.email=test@example.invalid", *args], text=True).strip()

        git("commit", "--allow-empty", "-qm", "Base without adapters")
        base = git("rev-parse", "HEAD")
        git("switch", "-qc", "with-adapters")
        for name in ("scripts/task_review_gate.py", "scripts/review_snapshot.py"):
            dest = self.repo / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / name, dest)
        git("add", "scripts")
        git("commit", "-qm", "Checkout adapters")
        settings = {"codex": ".codex/hooks.json", "claude": ".claude/settings.json"}

        def event(client, name, **data):
            hooks = json.loads((ROOT / settings[client]).read_text())["hooks"]
            payload = dict(session_id=client, cwd=str(self.repo), hook_event_name=name, **data)
            return json.loads(subprocess.check_output(hooks[name][0]["hooks"][0]["command"], shell=True,
                              input=json.dumps(payload), cwd=self.repo, text=True, env={**os.environ,
                              "CLAUDE_PROJECT_DIR": str(self.repo), "XDG_CACHE_HOME": str(self.workspace / "cache")}))

        for client in settings:
            event(client, "UserPromptSubmit", prompt="Implement a change on the older base.")
        git("switch", "-qc", "task", base)
        (self.repo / "New.kt").write_text("val verified = false\n")
        for client in settings:
            with self.subTest(client=client):
                self.assertEqual("block", event(client, "Stop", last_assistant_message="Done.")["decision"])
