"""Small repository guardrails, not a Kotlin/Gradle architecture analyzer."""
import argparse
from pathlib import Path
import re
import subprocess
import sys

LINK = re.compile(r"(?<!!)\[[^\]\n]+\]\(([^)\n]+)\)")
REFERENCE_FILE = re.compile(r"<!-- reference-file: ([^\n]+) -->")
REFERENCE_REVISION = re.compile(r"<!-- reference-revision: ([0-9a-f]{40}) -->")
SOURCE_LINK = re.compile(r"https://github\.com/novasamatech/nova-wallet-android/blob/([^/]+)/([^#]+)(?:#.*)?")
PROJECT = re.compile(r"""project\(\s*(?:path\s*[:=]\s*)?["'](:[^"']+)["']""")
REQUIRED_TOPICS = {
    "architecture", "code-style", "workflow", "ui", "data-and-state",
    "transactions", "analytics", "infrastructure-auth", "bittensor",
    "testing", "instruction-maintenance", "reference-patterns", "migration",
}
ADDITIONAL_GUIDES = ("docs/adding-a-feature-module.md", "docs/swap-service-commission.md", "docs/task-review-hooks.md")
CORE_BUDGET = 1400
SCREEN_BUDGET = 5500
WORKFLOW_SECTIONS = ("author-checks", "independent-review", "handoff")
SCREEN_ROUTES = ("Ownership", "Dependency injection", "Kotlin", "Screen", "State", "Transactions", "Verification")


def without_fenced_code(content):
    prose = []
    opening = None
    for line in content.splitlines():
        fence = re.match(r"^ {0,3}(`{3,}|~{3,})(.*)$", line)
        if opening is not None:
            if (fence and fence[1][0] == opening[0] and len(fence[1]) >= len(opening)
                    and not fence[2].strip()):
                opening = None
        elif fence and not (fence[1][0] == "`" and "`" in fence[2]):
            opening = fence[1]
        else:
            prose.append(line)
    return "\n".join(prose)


def document_links(content):
    # Only prose links are reading routes. This supports the inline Markdown
    # links used by these docs, not every Markdown extension or reference syntax.
    prose = without_fenced_code(content)
    prose = re.sub(r"<!--.*?-->", "", prose, flags=re.S)
    # Preserve a nonempty label in [`code`](target), but mask links inside code spans.
    prose = re.sub(r"`+[^`\n]*`+", "code", prose)
    return LINK.findall(prose)


def section_text(content, anchor):
    """Reading routes target level-two headings in the project guides."""
    sections = re.split(r"^## (.+)$", content, flags=re.M)
    for title, body in zip(sections[1::2], sections[2::2]):
        if title.strip().lower().replace(" ", "-") == anchor:
            return body
    return None


def reading_budgets(root, entry_text):
    """Measure the common route and a cross-layer screen using the entry's actual links."""
    errors = []
    required = section_text(entry_text, "required-reading")
    table = section_text(entry_text, "task-routes")
    if required is None or table is None:
        return {}, ["AGENTS.md needs Required reading and Task routes sections"]
    rows = {}
    for line in table.splitlines():
        fields = line.strip().strip("|").split("|")
        if len(fields) == 2:
            rows[fields[0].strip()] = document_links(fields[1])
    core = document_links(required)
    for section in WORKFLOW_SECTIONS:
        link = f"docs/engineering/workflow.md#{section}"
        if link not in core:
            errors.append(f"Missing shared workflow route: {link}")
    screen = list(core)
    for name in SCREEN_ROUTES:
        if not rows.get(name):
            errors.append(f"Missing transaction-screen route: {name}")
        screen.extend(rows.get(name, []))

    sizes = {}
    for name, links, limit in (("Core", core, CORE_BUDGET), ("Transaction screen", screen, SCREEN_BUDGET)):
        files = {}
        for link in links:
            path, _, anchor = link.partition("#")
            files.setdefault(path, set()).add(anchor)
        words = len(entry_text.split())
        for relative, anchors in files.items():
            path = (root / relative).resolve()
            if not path.is_relative_to(root.resolve()) or not path.is_file():
                continue  # Reported by the general link check.
            content = path.read_text(encoding="utf-8")
            if "" in anchors:
                words += len(content.split())
            for anchor in sorted(anchors - {""}):
                section = section_text(content, anchor)
                if section is None:
                    errors.append(f"Missing reading section: {relative}#{anchor}")
                elif "" not in anchors:
                    words += len(section.split())
        sizes[name] = (words, limit)
        if words > limit:
            errors.append(f"{name} reading route exceeds {limit} words: {words}")
    return sizes, errors


def check(root, verify_reference_revision=False):
    errors = []
    entry = root / "AGENTS.md"
    bridge = root / "CLAUDE.md"
    topics = root / "docs/engineering"
    for path in (entry, bridge):
        if not path.is_file():
            errors.append(f"Missing {path.name}")
    if errors:
        return errors

    entry_text = entry.read_text(encoding="utf-8")
    if len(entry_text.splitlines()) > 100 or len(entry_text.encode("utf-8")) > 8192:
        errors.append("AGENTS.md exceeds the 100-line / 8 KiB routing budget")
    if bridge.read_text(encoding="utf-8").strip() != "@AGENTS.md":
        errors.append("CLAUDE.md must contain only @AGENTS.md")
    _, budget_errors = reading_budgets(root, entry_text)
    errors.extend(budget_errors)

    routes = {link.split("#", 1)[0] for link in document_links(entry_text)}
    discovered_topics = {path.stem for path in topics.glob("*.md")}
    for name in sorted(REQUIRED_TOPICS | discovered_topics):
        relative = f"docs/engineering/{name}.md"
        if not (root / relative).is_file():
            errors.append(f"Missing topic: {relative}")
        if relative not in routes:
            errors.append(f"Unrouted topic: {relative}")

    documents = [entry, *sorted(topics.glob("*.md"))]
    for relative in ADDITIONAL_GUIDES:
        if relative not in routes:
            errors.append(f"Unrouted guide: {relative}")
        if not (root / relative).is_file():
            errors.append(f"Missing guide: {relative}")
        else:
            documents.append(root / relative)
    for path in documents:
        content = path.read_text(encoding="utf-8")
        budget = 20480 if path.name == "bittensor.md" else 12288
        if path != entry and len(content.encode("utf-8")) > budget:
            errors.append(f"Topic exceeds {budget} byte budget: {path.relative_to(root)}")
        # Anchors are not interpreted.
        for link in document_links(content):
            target = link.split("#", 1)[0]
            if not target or re.match(r"[a-zA-Z][a-zA-Z0-9+.-]*:", target):
                continue
            resolved = (path.parent / target).resolve()
            if not resolved.is_relative_to(root.resolve()) or not resolved.exists():
                errors.append(f"Broken/local-outside link in {path.relative_to(root)}: {link}")

    references = topics / "reference-patterns.md"
    if references.is_file():
        content = references.read_text(encoding="utf-8")
        revision = REFERENCE_REVISION.search(content)
        paths = REFERENCE_FILE.findall(content)
        if not revision or not paths:
            errors.append("Reference catalog needs a pinned revision and reference-file markers")
        elif verify_reference_revision:
            sources = [(revision[1], path) for path in paths]
            for link in document_links(content):
                match = SOURCE_LINK.fullmatch(link)
                if match:
                    commit, source = match.groups()
                    if re.fullmatch(r"[0-9a-f]{40}", commit):
                        sources.append((commit, source))
                    else:
                        errors.append(f"Reference must pin the full commit SHA: {link}")
            for commit, path in sources:
                result = subprocess.run(
                    ["git", "-C", str(root), "cat-file", "-t", f"{commit}:{path}"],
                    capture_output=True, text=True, check=False,
                )
                if result.returncode or result.stdout.strip() != "blob":
                    errors.append(f"Pinned reference unavailable: {path} at {commit}")

    # Deliberately limited to literal project(...) dependencies. Dynamic Gradle
    # expressions and source-level ownership still require compilation and review.
    for pattern in ("feature-*/**/build.gradle", "feature-*/**/build.gradle.kts"):
        for path in sorted(root.glob(pattern)):
            content = path.read_text(encoding="utf-8")
            content = re.sub(r"/\*.*?\*/", "", content, flags=re.S)
            content = re.sub(r"//[^\n]*", "", content)
            for dependency in PROJECT.findall(content):
                if dependency.startswith(":feature-") and dependency.endswith("-impl"):
                    errors.append(f"Feature implementation dependency in {path.relative_to(root)}: {dependency}")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--verify-reference-revision", action="store_true")
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    errors = check(root, args.verify_reference_revision)
    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    print("PASS: instruction routing, local links, budgets, Claude bridge and literal feature boundaries")
    sizes, _ = reading_budgets(root, (root / "AGENTS.md").read_text(encoding="utf-8"))
    for name, (words, limit) in sizes.items():
        print(f"{name} reading route: {words}/{limit} words")
    if args.verify_reference_revision:
        print("PASS: pinned reference objects exist locally")
    return 0


if __name__ == "__main__":
    sys.exit(main())
