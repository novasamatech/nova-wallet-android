import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import task_review_gate as gate


class TaskReviewGateTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)
        self.repo = self.tmp / "nova-wallet-android"
        self.repo.mkdir()
        subprocess.run(["git", "init", "-q", str(self.repo)], check=True)
        cache = patch.dict(os.environ, XDG_CACHE_HOME=str(self.tmp / "cache"))
        cache.start()
        self.addCleanup(cache.stop)
        self.runtime = "codex"

    def event(self, name, **fields):
        return gate.process(self.runtime, {"hook_event_name": name, "session_id": "session",
                                          "cwd": str(self.repo), **fields})

    def begin(self):
        self.event("UserPromptSubmit", prompt="Change the calculation.")
        self.edit("1")

    def edit(self, value):
        (self.repo / "Math.kt").write_text("val answer = " + value + "\n")

    def start(self, agent="reviewer", role="code_reviewer", **fields):
        event = self.event("SubagentStart", agent_id=agent, agent_type=role, **fields)
        return event.get("hookSpecificOutput", {}).get("additionalContext", "")

    def complete(self, token, verdict="PASS", agent="reviewer", role="code_reviewer",
                 evidence="Checked the full change and its callers.", **fields):
        return self.event("SubagentStop", agent_id=agent, agent_type=role,
                   last_assistant_message=evidence + "\nNOVA-REVIEW " +
                                          token + " " + verdict, **fields)

    def token(self, context):
        return re.search(r"NOVA-REVIEW (\w+) PASS", context)[1]

    def stop(self, verdict="PASS", **fields):
        message = ("## Проверка валидатора\n\n" + verdict + " — смотрели изменение и вызывающий код."
                   "\n\n## Что решили закрепить в инструкциях\n\nПравило уже есть.")
        return self.event("Stop", last_assistant_message=message, **fields)

    def test_real_reviewer_required_and_post_review_edits_invalidate_receipt(self):
        self.begin()
        blocked = self.stop()
        self.assertEqual("block", blocked["decision"])
        self.event("UserPromptSubmit", prompt=blocked["reason"], turn_id="automatic-continuation")
        token = self.token(self.start())
        self.assertIn("+val answer = 1", gate.reviewer_diff(self.runtime, "session", token))
        self.complete(token)
        self.edit("2")
        self.assertEqual("block", self.stop()["decision"])
        self.complete(self.token(self.start("second")), agent="second")
        self.assertEqual({}, self.stop())
        self.assertFalse(list((self.tmp / "cache").rglob("*.diff")))

    def test_handback_can_hold_report_and_heading_only_is_not_enough(self):
        self.runtime = "claude"
        self.begin()
        token = self.token(self.start())
        self.event("PostToolUse", tool_name="SubagentHandback", agent_id="reviewer",
                   tool_input={"message": "Reviewed the changed file.\nNOVA-REVIEW " + token + " PASS"})
        self.event("SubagentStop", agent_id="reviewer", agent_type="code_reviewer",
                   last_assistant_message="Report delivered.")
        self.assertEqual("block", self.event("Stop", last_assistant_message="PASS")["decision"])
        self.assertEqual({}, self.stop())

    def test_no_code_or_unchanged_dirty_files_do_not_require_a_review(self):
        self.edit("1")
        self.event("UserPromptSubmit", prompt="Explain the change.")
        (self.repo / "AGENTS.md").write_text("# Documentation")
        self.assertEqual({}, self.event("Stop", last_assistant_message="Explanation."))

    def test_new_request_and_midturn_steer_invalidate_old_agents(self):
        self.begin()
        first = self.token(self.start())
        self.event("UserPromptSubmit", prompt="Also explain the reasoning.")
        self.complete(first)
        self.assertEqual("block", self.stop()["decision"])
        self.complete(self.token(self.start("second")), agent="second")
        self.assertEqual({}, self.stop())
        self.event("UserPromptSubmit", prompt="Make another change.")
        self.edit("2")
        self.assertEqual("block", self.stop()["decision"])

    def test_steer_retains_findings_and_rounds_until_a_completed_handoff(self):
        self.begin()
        self.complete(self.token(self.start("first")), "FINDINGS", agent="first",
                      evidence="R1.1: Wrong fee amount.")
        self.event("UserPromptSubmit", prompt="Also adjust its caller.")
        (self.repo / "Caller.kt").write_text("val fee = answer")
        self.assertEqual("block", self.stop()["decision"])

        second = self.start("second")
        self.assertIn("R1.1: Wrong fee amount.", second)
        self.assertIn("R2.1: concrete problem", second)
        frozen = gate.reviewer_diff(self.runtime, "session", self.token(second))
        self.assertIn("Math.kt", frozen)
        self.assertIn("Caller.kt", frozen)
        self.complete(self.token(second), "FINDINGS", agent="second", evidence=(
            "R1.1 FIXED: Correct amount.\nR2.1: Caller still rounds the result."))

        (self.repo / "Caller.kt").write_text("val exactFee = answer")
        third = self.start("third")
        self.assertIn("R2.1: Caller still rounds the result.", third)
        self.complete(self.token(third), agent="third", evidence=(
            "R1.1 FIXED: Correct amount.\nR2.1 FIXED: Caller retains precision."))
        self.assertIn("R1.1", self.stop()["reason"])
        self.assertEqual({}, self.stop("PASS.\nR1.1: wrong fee → corrected amount\nR2.1: rounding → retained precision"))

        self.event("UserPromptSubmit", prompt="Make a different change.")
        self.edit("newTask")
        fresh = self.start("new-task")
        self.assertNotIn("Wrong fee amount.", fresh)
        self.assertIn("R1.1: concrete problem", fresh)
        self.assertNotIn("Caller.kt", gate.reviewer_diff(self.runtime, "session", self.token(fresh)))
        self.complete(self.token(fresh), agent="new-task")
        self.assertEqual({}, self.stop())

    def test_foreign_worker_bogus_marker_and_self_report_cannot_approve(self):
        self.begin()
        self.start("worker", role="worker")
        self.complete("made-up", agent="worker", role="worker")
        self.start()
        self.complete("author-self-report")
        self.assertEqual("block", self.stop()["decision"])

    def test_duplicate_hooks_share_challenge_and_do_not_double_continue(self):
        self.begin()
        text = self.start()
        self.assertEqual(text, self.start())
        self.complete(self.token(text))
        self.complete(self.token(text))
        self.event("SubagentStart", agent_id="unfinished", agent_type="worker")
        first = self.stop()
        self.assertEqual("block", first["decision"])
        self.assertEqual(first, self.stop())
        self.event("SubagentStop", agent_id="unfinished", agent_type="worker")
        self.assertEqual({}, self.stop())

    def test_unavailable_reviewer_must_be_disclosed_and_retries_are_bounded(self):
        self.begin()
        self.assertEqual("block", self.stop("NOT RUN")["decision"])
        self.assertEqual({}, self.stop("NOT RUN"))
        self.event("UserPromptSubmit", prompt="Make another change.")
        self.edit("2")
        for turn in range(gate.MAX_CONTINUATIONS):
            self.assertEqual("block", self.stop(turn_id=str(turn))["decision"])
        failed = self.stop(turn_id="last")
        self.assertFalse(failed["continue"])
        self.assertIn("not verified", failed["systemMessage"])
        self.assertEqual(failed, self.stop(turn_id="last"))

    def test_findings_are_not_a_pass_and_can_be_reported_open(self):
        self.begin()
        self.complete(self.token(self.start()), verdict="FINDINGS", evidence="R1.1: The fee is rounded twice.")
        self.assertEqual("block", self.stop()["decision"])
        self.assertEqual({}, self.stop("FINDINGS — осталось замечание.\nR1.1: двойное округление → открыто до решения владельца"))

    def test_mixed_scope_includes_docs_and_assets_and_docs_invalidate_signed_code(self):
        self.begin()
        docs = self.repo / "AGENTS.md"
        docs.write_text("Rule before review")
        icon = self.repo / "icon.png"
        icon.write_bytes(b"image\0binary" * 10000)
        (self.repo / "local.properties").write_text("private")
        first = self.token(self.start())
        delta = gate.reviewer_diff(self.runtime, "session", first)
        for path in ("Math.kt", "AGENTS.md", "icon.png"):
            self.assertIn(path, delta)
        self.assertIn("+Rule before review", delta)
        self.assertIn("Binary contents changed", delta)
        self.assertNotIn("local.properties", delta)
        self.assertNotIn("image\0binary", delta)
        self.complete(first)
        docs.write_text("Rule revised after independent review")
        self.assertEqual("block", self.stop()["decision"])
        second = self.token(self.start("second"))
        self.assertIn("+Rule revised", gate.reviewer_diff(self.runtime, "session", second))
        self.complete(second, agent="second")
        icon.write_bytes(b"new binary\0bytes")
        self.assertEqual("block", self.stop()["decision"])
        self.complete(self.token(self.start("third")), agent="third")
        self.assertEqual({}, self.stop())
        self.event("UserPromptSubmit", prompt="Correct a typo in the instructions.")
        docs.write_text("Rule with typo corrected")
        self.assertEqual({}, self.event("Stop", last_assistant_message="Typo corrected."))

    def test_extensionless_executable_creation_and_deletion_trigger_review(self):
        self.event("UserPromptSubmit", prompt="Add the verifier.")
        script = self.repo / "scripts" / "verify"
        script.parent.mkdir()
        script.write_text("#!/bin/sh\nexit 0\n")
        script.chmod(0o755)
        self.assertEqual("block", self.stop()["decision"])
        self.complete(self.token(self.start()))
        self.assertEqual({}, self.stop())
        self.event("UserPromptSubmit", prompt="Remove the verifier.")
        script.unlink()
        self.assertEqual("block", self.stop()["decision"])
        self.complete(self.token(self.start("second")), agent="second")
        self.assertEqual({}, self.stop())

    def test_reverting_code_after_a_finding_still_requires_reporting_its_disposition(self):
        self.begin()
        self.complete(self.token(self.start()), "FINDINGS", evidence="R1.1: Dead implementation.")
        (self.repo / "Math.kt").unlink()
        self.assertEqual("block", self.stop()["decision"])
        self.complete(self.token(self.start("fresh")), agent="fresh", evidence="R1.1 FIXED: Dead code removed.")
        self.assertEqual("block", self.stop()["decision"])
        self.assertEqual({}, self.stop("PASS.\nR1.1: dead code → removed"))

    def test_multiple_round_findings_must_reach_followup_review_and_authors_handoff(self):
        self.begin()
        self.complete(self.token(self.start()), verdict="FINDINGS",
                      evidence="R1.1: The fee rounds up twice.\nR1.2: Nullable state changes retry behavior.")
        self.edit("newFee")
        second = self.start("second")
        self.assertIn("R1.1: The fee rounds up twice.", second)
        warning = self.complete(self.token(second), agent="second",
                                evidence="R1.1 FIXED: Verified a single rounding operation.")
        self.assertIn("R1.2", warning["systemMessage"])
        self.assertEqual("block", self.stop()["decision"])
        third = self.start("third")
        self.complete(self.token(third), agent="third", verdict="FINDINGS",
                      evidence="R1.1 FIXED: Single rounding.\nR1.2 OPEN: Retry still ambiguous.\nR3.1: Missing unit.")
        self.edit("correctedFeeAndUnit")
        last = self.start("last")
        self.assertIn("R3.1: Missing unit.", last)
        self.complete(self.token(last), agent="last", evidence=(
            "R1.1 FIXED: Single rounding.\nR1.2 FIXED: Explicit retry result.\nR3.1 DISMISSED: Unit is in type."))
        self.assertIn("R1.2", self.stop()["reason"])
        partial = "PASS.\nR1.1: double rounding → use single rounding\nR1.2: retry ambiguity → use an explicit result"
        self.assertIn("R3.1", self.stop(partial)["reason"])
        self.assertEqual({}, self.stop(partial + "\nR3.1: missing unit → dismissed because the type declares it"))
        self.event("UserPromptSubmit", prompt="Make another change.")
        self.edit("unrelated")
        self.complete(self.token(self.start("new")), agent="new")
        self.assertEqual({}, self.stop())

    def test_unlabeled_findings_and_unavailable_followup_are_visible(self):
        self.begin()
        response = self.complete(self.token(self.start("bad")), "FINDINGS", agent="bad", evidence="A serious problem.")
        self.assertIn("invalid", response["systemMessage"])
        self.assertIn("invalid", self.stop()["reason"])
        self.complete(self.token(self.start("corrected")), "FINDINGS", agent="corrected",
                      evidence="R2.1: Incorrect amount.")
        self.edit("fixedAmount")
        self.complete(self.token(self.start("offline")), "NOT RUN", agent="offline",
                      evidence="The reviewer could not read the file.")
        self.assertEqual("block", self.stop("NOT RUN — файл недоступен")["decision"])
        self.assertEqual({}, self.stop("NOT RUN — файл недоступен.\nR2.1: неверная сумма → исправлена, перепроверка ещё нужна"))

    def test_codex_runtime_fallback_verifies_child_and_parent_identity(self):
        self.begin()
        transcript = self.tmp / "agent.jsonl"
        meta = {"id": "reviewer", "source": {"subagent": {"thread_spawn": {
            "parent_thread_id": "foreign", "agent_path": "/root/code_reviewer"}}}}
        transcript.write_text(json.dumps({"type": "session_meta", "payload": meta}) + "\n")
        self.complete(self.token(self.start(role="default")), role="default", agent_transcript_path=str(transcript))
        self.assertEqual("block", self.stop()["decision"])
        meta["source"]["subagent"]["thread_spawn"]["parent_thread_id"] = "session"
        transcript.write_text(json.dumps({"type": "session_meta", "payload": meta}) + "\n")
        self.complete(self.token(self.start(role="default")), role="default", agent_transcript_path=str(transcript))
        self.assertEqual({}, self.stop())

    def test_codex_named_reviewer_can_repeat_with_a_fresh_unique_name(self):
        self.begin()

        def desktop_run(agent_id, agent_path, verdict, evidence):
            # Start only has the default profile. Stop supplies the runtime child's transcript.
            token = self.token(self.start(agent_id, role="default"))
            child = self.tmp / (agent_id + ".jsonl")
            meta = {"id": agent_id, "source": {"subagent": {"thread_spawn": {
                "parent_thread_id": "session", "agent_path": agent_path}}}}
            child.write_text(json.dumps({"type": "session_meta", "payload": meta}) + "\n")
            self.complete(token, agent=agent_id, role="default", verdict=verdict, evidence=evidence,
                          agent_transcript_path=str(child))
            return token

        desktop_run("worker-id", "/root/writer", "PASS", "I reviewed the code.")
        self.assertEqual("block", self.stop()["decision"])
        first = desktop_run("first-review-id", "/root/code_reviewer_first01", "FINDINGS", "R2.1: Incorrect fee.")
        self.assertIn("FINDINGS", self.stop()["reason"])
        self.edit("fixed")
        self.assertEqual("block", self.stop()["decision"])
        second = desktop_run("second-review-id", "/root/code_reviewer_second02", "PASS", "R2.1 FIXED: Corrected fee test passes.")
        self.assertNotEqual(first, second)
        self.assertEqual({}, self.stop("PASS.\nR2.1: fee was incorrect → corrected calculation and tested"))

    def test_name_only_reviewer_is_a_top_level_codex_task_with_unambiguous_name(self):
        for path in ("/root/code_reviewer_", "/root/code_reviewer_a_b", "/root/code_reviewer_A1-test",
                     "/root/worker/code_reviewer_42", "/root/worker_reviewer"):
            with self.subTest(path=path):
                self.assertFalse(gate.reviewer("codex", {"agent_type": "default", "agent_path": path}))
        self.assertFalse(gate.reviewer("claude", {"agent_type": "default", "agent_path": "/root/code_reviewer_a"}))
        self.assertFalse(gate.reviewer("codex", {"agent_type": "worker", "agent_path": "/root/code_reviewer_a"}))

    def test_checkout_task_reviews_new_worktree_and_ignores_preexisting_sibling(self):
        git = ["git", "-C", str(self.repo)]
        subprocess.run([*git, "-c", "user.name=Test", "-c", "user.email=test@example.com",
                        "commit", "-q", "--allow-empty", "-m", "Base"], check=True)
        old = self.tmp / "existing"
        new = self.tmp / "new"
        subprocess.run([*git, "worktree", "add", "-q", "--detach", str(old), "HEAD"], check=True)
        self.event("UserPromptSubmit", prompt="Implement the change in a new worktree.")
        (old / "Other.kt").write_text("val unrelated = 1")
        subprocess.run([*git, "worktree", "add", "-q", "--detach", str(new), "HEAD"], check=True)
        (new / "Work.kt").write_text("val fromNewCheckout = 1")
        self.assertEqual("block", self.stop()["decision"])
        token = self.token(self.start())
        frozen = gate.reviewer_diff(self.runtime, "session", token)
        self.assertIn("fromNewCheckout", frozen)
        self.assertNotIn("unrelated", frozen)
        self.complete(token)
        (new / "Work.kt").write_text("val fromNewCheckout = 2")
        self.assertEqual("block", self.stop()["decision"])
        self.complete(self.token(self.start("updated")), agent="updated")
        self.assertEqual({}, self.stop())

    def test_stop_before_first_worker_write_waits_then_reviews_completed_changes(self):
        self.event("UserPromptSubmit", prompt="Implement the change.")
        self.start("writer", role="worker")
        blocked = self.event("Stop", last_assistant_message="Looks clean.")
        self.assertEqual("block", blocked["decision"])
        self.event("UserPromptSubmit", prompt=blocked["reason"], turn_id="continuation")
        self.edit("fromWriter")
        self.event("SubagentStop", agent_id="writer", agent_type="worker")
        self.assertEqual("block", self.stop()["decision"])
        self.complete(self.token(self.start()))
        self.assertEqual({}, self.stop())

    def test_worker_completing_without_code_finishes_without_a_review_report(self):
        self.event("UserPromptSubmit", prompt="Inspect the checkout.")
        self.start("researcher", role="worker")
        self.assertEqual("block", self.event("Stop", last_assistant_message="Finished.")["decision"])
        self.event("SubagentStop", agent_id="researcher", agent_type="worker")
        self.assertEqual({}, self.event("Stop", last_assistant_message="Finished."))

    def test_other_stop_hook_can_continue_then_edit_already_reviewed_code(self):
        self.begin()
        self.complete(self.token(self.start()))
        self.assertEqual({}, self.stop())
        self.edit("additional")
        self.assertEqual("block", self.stop(stop_hook_active=True)["decision"])
        self.complete(self.token(self.start("fresh")), agent="fresh")
        self.assertEqual({}, self.stop())

    def test_failed_new_baseline_cannot_return_an_old_clean_verdict(self):
        self.begin()
        self.complete(self.token(self.start()))
        self.assertEqual({}, self.stop())
        with patch.object(gate.snapshot, "capture", side_effect=OSError("cannot read Git")):
            self.event("UserPromptSubmit", prompt="Make another change.")
        self.edit("2")
        stopped = self.stop()
        self.assertFalse(stopped["continue"])
        self.assertIn("baseline", stopped["systemMessage"])

    def test_freezing_review_creates_paths_fingerprint_and_patch_with_one_git_comparison(self):
        self.begin()
        with patch.object(gate.snapshot, "_changed_states", wraps=gate.snapshot._changed_states) as compare:
            token = self.token(self.start())
        compare.assert_called_once()
        self.assertIn("val answer", gate.reviewer_diff(self.runtime, "session", token))
        self.complete(token)
        self.assertEqual({}, self.stop())

    def test_child_stopping_does_not_trigger_a_review_of_the_reviewer(self):
        self.begin()
        self.assertEqual({}, self.event("Stop", agent_id="child", last_assistant_message="Review finished."))
        self.assertEqual("block", self.stop()["decision"])


if __name__ == "__main__":
    unittest.main()
