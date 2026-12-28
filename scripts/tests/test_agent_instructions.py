import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from types import SimpleNamespace

SCRIPT = Path(__file__).resolve().parents[1] / "check_agent_instructions.py"
SPEC = importlib.util.spec_from_file_location("agent_checks", SCRIPT)
CHECKS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECKS)


class AgentInstructionChecksTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.write("CLAUDE.md", "@AGENTS.md\n")
        routes = []
        for name in sorted(CHECKS.REQUIRED_TOPICS):
            path = f"docs/engineering/{name}.md"
            self.write(path, f"# {name}\n")
            routes.append(f"[{name}]({path})")
        for path in CHECKS.ADDITIONAL_GUIDES:
            self.write(path, "# Guide\n")
            routes.append(f"[Guide]({path})")
        workflow = "docs/engineering/workflow.md"
        self.write(workflow, "# Workflow\n## Author checks\n## Independent review\nCheck the diff.\n## Handoff\n")
        core = f"[Independent review]({workflow}#independent-review)"
        self.write("AGENTS.md", "\n".join([
            "## Required reading", core, f"[Author]({workflow}#author-checks) [Handoff]({workflow}#handoff)",
            "## Task routes", "| Work | Guidance |", "|---|---|",
            *(f"| {name} | {core} |" for name in CHECKS.SCREEN_ROUTES), "## Other routes", *routes,
        ]))
        self.write(
            "docs/engineering/reference-patterns.md",
            "<!-- reference-revision: " + "a" * 40 + " -->\n"
            "<!-- reference-file: example.kt -->\n",
        )

    def write(self, path, content):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(content, encoding="utf-8")

    def test_valid_routes(self):
        self.assertEqual([], CHECKS.check(self.root))

    def test_claude_must_not_duplicate_rules(self):
        self.write("CLAUDE.md", "@AGENTS.md\nAdditional competing rules")
        self.assertIn("CLAUDE.md must contain only @AGENTS.md", CHECKS.check(self.root))

    def test_missing_topic_and_link(self):
        (self.root / "docs/engineering/ui.md").unlink()
        errors = CHECKS.check(self.root)
        self.assertTrue(any("Missing topic:" in error for error in errors))
        self.assertTrue(any("Broken/local-outside link" in error for error in errors))

    def test_root_budget(self):
        self.write("AGENTS.md", "\n" * 101)
        self.assertTrue(any("routing budget" in error for error in CHECKS.check(self.root)))

    def test_topic_budget(self):
        self.write("docs/engineering/ui.md", "a" * 12289)
        self.assertTrue(any("byte budget" in error for error in CHECKS.check(self.root)))

    def test_route_counts_shared_section_once_and_skips_other_sections(self):
        self.write("docs/engineering/workflow.md", "# Workflow\n## Author checks\n## Independent review\none two\n## Handoff\n## Jira\n" + "other " * 100)
        entry = (self.root / "AGENTS.md").read_text()
        sizes, errors = CHECKS.reading_budgets(self.root, entry)
        self.assertEqual([], errors)
        self.assertEqual(len(entry.split()) + 2, sizes["Core"][0])
        self.assertEqual(sizes["Core"][0], sizes["Transaction screen"][0])

    def test_combined_read_exceeds_budget_even_when_documents_fit_individually(self):
        entry = (self.root / "AGENTS.md").read_text()
        for name, topic in zip(CHECKS.SCREEN_ROUTES, ["ui", "architecture", "code-style", "testing", "data-and-state", "transactions", "analytics"]):
            self.write(f"docs/engineering/{topic}.md", "word " * 850)
            entry = entry.replace(f"| {name} | [Independent review](docs/engineering/workflow.md#independent-review)",
                                  f"| {name} | [Topic](docs/engineering/{topic}.md)")
        self.write("AGENTS.md", entry)
        errors = CHECKS.check(self.root)
        self.assertEqual(1, len(errors))
        self.assertIn("Transaction screen reading route exceeds", errors[0])

    def test_missing_reading_anchor_and_unrouted_task_are_reported(self):
        entry = (self.root / "AGENTS.md").read_text()
        self.write("AGENTS.md", entry.replace("#independent-review)", "#typo)").replace("| State |", "| Other |"))
        errors = CHECKS.check(self.root)
        self.assertIn("Missing reading section: docs/engineering/workflow.md#typo", errors)
        self.assertIn("Missing transaction-screen route: State", errors)

    def test_topic_requires_route(self):
        entry = self.root / "AGENTS.md"
        entry.write_text(entry.read_text().replace("docs/engineering/ui.md", "#ui"))
        self.assertIn("Unrouted topic: docs/engineering/ui.md", CHECKS.check(self.root))

    def test_new_topic_cannot_be_silently_unrouted(self):
        self.write("docs/engineering/new-topic.md", "# New topic")
        self.assertIn("Unrouted topic: docs/engineering/new-topic.md", CHECKS.check(self.root))

    def test_path_in_comment_or_code_is_not_a_reading_route(self):
        entry = self.root / "AGENTS.md"
        original = entry.read_text(encoding="utf-8")
        for replacement in (
            "<!-- [UI](docs/engineering/ui.md) -->",
            "```markdown\n[UI](docs/engineering/ui.md)\n```",
            "~~~markdown\n[UI](docs/engineering/ui.md)\n~~~",
            "```markdown\n[UI](docs/engineering/ui.md)\n````",
            "~~~markdown\n[UI](docs/engineering/ui.md)\n~~~~",
            "```markdown\n[UI](docs/engineering/ui.md)",
            "`[UI](docs/engineering/ui.md)`",
        ):
            with self.subTest(replacement=replacement):
                entry.write_text(original.replace("[ui](docs/engineering/ui.md)", replacement), encoding="utf-8")
                self.assertIn("Unrouted topic: docs/engineering/ui.md", CHECKS.check(self.root))

    def test_code_in_link_label_preserves_route_and_target_validation(self):
        entry = self.root / "AGENTS.md"
        entry.write_text(entry.read_text(encoding="utf-8").replace(
            "[ui](docs/engineering/ui.md)", "[`ui`](docs/engineering/ui.md)"
        ), encoding="utf-8")
        self.assertEqual([], CHECKS.check(self.root))
        self.write("docs/engineering/ui.md", "[`missing`](missing.md)")
        self.assertTrue(any("Broken/local-outside link" in error for error in CHECKS.check(self.root)))

    def test_links_in_routed_feature_and_commission_guides_are_checked(self):
        for path in ("docs/adding-a-feature-module.md", "docs/swap-service-commission.md"):
            with self.subTest(path=path):
                self.write(path, "[Missing](engineering/missing.md)")
                self.assertTrue(any(f"Broken/local-outside link in {path}" in error
                                    for error in CHECKS.check(self.root)))
                self.write(path, "# Guide")

    def test_missing_links_in_code_and_comments_are_ignored(self):
        self.write("docs/engineering/ui.md", "<!-- [Missing](missing.md) -->\n"
                   "```markdown\n[Missing](missing.md)\n```\n"
                   "~~~markdown\n[Missing](missing.md)\n~~~\n"
                   "`[Missing](missing.md)`")
        self.assertEqual([], CHECKS.check(self.root))

    def test_missing_entry_point(self):
        (self.root / "AGENTS.md").unlink()
        self.assertEqual(["Missing AGENTS.md"], CHECKS.check(self.root))

    def test_external_and_fragment_links_are_not_local_files(self):
        self.write("docs/engineering/ui.md", "[external](https://example.com) [section](#section)")
        self.assertEqual([], CHECKS.check(self.root))

    def test_link_cannot_escape_repository(self):
        self.write("docs/engineering/ui.md", "[outside](../../../outside.md)")
        self.assertTrue(any("local-outside" in error for error in CHECKS.check(self.root)))

    def test_literal_feature_impl_dependency_is_rejected(self):
        self.write("feature-one-impl/build.gradle", "implementation project(':feature-two-impl')")
        self.write("feature-three-impl/build.gradle.kts", 'implementation(project(path = ":feature-two-impl"))')
        errors = CHECKS.check(self.root)
        self.assertEqual(2, sum("implementation dependency" in error for error in errors))

    def test_api_and_app_dependencies_are_allowed_comments_ignored(self):
        self.write("feature-one-impl/build.gradle", "implementation project(':feature-two-api')\n"
                   "// implementation project(':feature-two-impl')\n"
                   "/* implementation project(':feature-three-impl') */")
        self.write("app/build.gradle", "implementation project(':feature-two-impl')")
        self.assertEqual([], CHECKS.check(self.root))

    def test_missing_reference_marker(self):
        self.write("docs/engineering/reference-patterns.md", "# References")
        self.assertTrue(any("pinned revision" in error for error in CHECKS.check(self.root)))

    def test_screen_source_link_is_checked_at_its_own_revision(self):
        commit = "b" * 40
        references = self.root / "docs/engineering/reference-patterns.md"
        with references.open("a", encoding="utf-8") as stream:
            stream.write(f"[Screen](https://github.com/novasamatech/nova-wallet-android/blob/{commit}/Screen.kt#L12)\n")
        present = SimpleNamespace(returncode=0, stdout="blob")
        missing = SimpleNamespace(returncode=128, stdout="")
        with patch.object(CHECKS.subprocess, "run", side_effect=[present, missing]) as command:
            self.assertEqual([f"Pinned reference unavailable: Screen.kt at {commit}"], CHECKS.check(self.root, True))
            self.assertEqual(f"{commit}:Screen.kt", command.call_args.args[0][-1])

    def test_missing_pinned_object_is_reported_only_when_requested(self):
        missing = SimpleNamespace(returncode=128, stdout="")
        with patch.object(CHECKS.subprocess, "run", return_value=missing) as command:
            self.assertEqual([], CHECKS.check(self.root))
            command.assert_not_called()
            self.assertTrue(any("Pinned reference unavailable" in error
                                for error in CHECKS.check(self.root, True)))

    def test_reference_to_a_moving_branch_is_rejected(self):
        link = "https://github.com/novasamatech/nova-wallet-android/blob/master/Screen.kt"
        references = self.root / "docs/engineering/reference-patterns.md"
        with references.open("a", encoding="utf-8") as stream:
            stream.write(f"[Screen]({link})\n")
        with patch.object(CHECKS.subprocess, "run", return_value=SimpleNamespace(returncode=0, stdout="blob")):
            self.assertIn(f"Reference must pin the full commit SHA: {link}", CHECKS.check(self.root, True))


if __name__ == "__main__":
    unittest.main()
