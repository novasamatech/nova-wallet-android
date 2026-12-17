"""Install the Android review adapters in its enclosing NovaWallet Workspace."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[1]
BUNDLE = ".nova-wallet-review"
START = "<!-- nova-android-review:start -->"
END = "<!-- nova-android-review:end -->"
ROUTE = f"""{START}
## Android code review

For work in `nova-wallet-android` or one of its Git worktrees, read the selected
checkout's AGENTS.md and applicable topics. Follow the installed
[{BUNDLE} review contract]({BUNDLE}/workflow.md#independent-review) for every
user request that changes Android code. Call a fresh `code_reviewer` for the
combined final task diff before replying. Include its findings and their fixes,
then the decisions about instruction updates. This route applies only to Android.
{END}"""


def json_text(value):
    return (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode()


def digest(content):
    return hashlib.sha256(content).hexdigest()


def add_route(text):
    if START not in text and END not in text:
        return text.rstrip() + "\n\n" + ROUTE + "\n"
    if text.count(START) != 1 or text.count(END) != 1 or text.index(START) > text.index(END):
        raise ValueError("Incomplete managed Android review section")
    before, _, tail = text.partition(START)
    _, _, after = tail.partition(END)
    return before + ROUTE + after


def bundled_guides():
    """Keep guide-to-guide links stable across checkout switches and link examples to source."""
    guides = ROOT / "docs/engineering"
    bundled = {}
    for guide in guides.glob("*.md"):
        def source_link(match):
            relative = os.path.normpath(os.path.join("docs/engineering", match[1]))
            return "](../nova-wallet-android/" + relative

        content = re.sub(r"\]\((\.\./[^)#\s]+)", source_link, guide.read_text())
        bundled[f"{BUNDLE}/{guide.name}"] = content.encode()
    return bundled


def install(workspace, check=False):
    if not (workspace / "nova-wallet-android" / ".git").exists():
        raise ValueError("Expected a NovaWallet Workspace containing nova-wallet-android")
    manifest = workspace / BUNDLE / "installed.json"
    previous = json.loads(manifest.read_text()) if manifest.exists() else {}
    # Keep this executable snapshot usable when the main checkout changes branches.
    sources = {
        f"{BUNDLE}/task_review_gate.py": "scripts/task_review_gate.py",
        f"{BUNDLE}/review_snapshot.py": "scripts/review_snapshot.py",
        ".codex/agents/code_reviewer.toml": ".codex/agents/code_reviewer.toml",
        ".claude/agents/code_reviewer.md": ".claude/agents/code_reviewer.md",
    }
    wanted = {path: (ROOT / source).read_bytes() for path, source in sources.items()}
    wanted.update(bundled_guides())
    owned = {path: digest(content) for path, content in wanted.items()}
    for name, content in wanted.items():
        path = workspace / name
        if path.exists() and path.read_bytes() != content and digest(path.read_bytes()) != previous.get(name):
            raise ValueError(f"Existing local file differs: {path}")

    for name in ("AGENTS.md", "CLAUDE.md"):
        path = workspace / name
        wanted[name] = add_route(path.read_text() if path.exists() else "").encode()
    for client, name in (("codex", ".codex/hooks.json"), ("claude", ".claude/settings.json")):
        path = workspace / name
        settings = json.loads(path.read_text()) if path.exists() else {}
        hooks = settings.setdefault("hooks", {})
        command = shlex.join(["python3", str(workspace / BUNDLE / "task_review_gate.py"), client])
        project_hooks = json.loads((ROOT / name).read_text())["hooks"]
        for event, groups in project_hooks.items():
            target = hooks.setdefault(event, [])
            for group in groups:
                for handler in group["hooks"]:
                    handler["command"] = command
                if group not in target:
                    target.append(group)
        wanted[name] = json_text(settings)
    wanted[str(manifest.relative_to(workspace))] = json_text(owned)

    pending = []
    for name, content in wanted.items():
        path = workspace / name
        if path.resolve() != path:
            raise ValueError(f"Refusing to replace a symlink: {path}")
        if not path.exists() or path.read_bytes() != content:
            pending.append((path, content))
    if check:
        return [str(path.relative_to(workspace)) for path, _ in pending]
    for path, content in pending:
        path.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as handle:
            handle.write(content)
            temporary = Path(handle.name)
        os.replace(temporary, path)
    return []


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workspace", type=Path)
    parser.add_argument("--check", action="store_true", help="Report missing or outdated adapters")
    args = parser.parse_args()
    try:
        pending = install(args.workspace.resolve(), args.check)
    except (OSError, ValueError, TypeError) as error:
        parser.exit(2, f"{error}\n")
    if pending:
        print("Missing or outdated: " + ", ".join(pending), file=sys.stderr)
        return 1
    print("Android workspace review adapters are installed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
