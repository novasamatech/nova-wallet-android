"""Compare Android source against its working and staged contents at task start."""

import codecs
import difflib
import hashlib
import io
import json
import os
from pathlib import Path
import stat
import subprocess


def _git(root, *args, data=None):
    return subprocess.run(
        ["git", "--no-optional-locks", "--literal-pathspecs", "-C", str(root), *args],
        input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True,
    ).stdout


def _reviewable(path):
    file = Path(path)
    name = file.name.lower()
    return not (name in {"local.properties", "key.properties", "keystore.properties", "google-services.json"}
                or name == ".env" or name.startswith(".env.")
                or file.suffix.lower() in {".jks", ".keystore", ".pem", ".p12", ".key", ".der"})


def _code(path):
    file = Path(path)
    name = file.name.lower()
    if len(file.parts) >= 3 and file.parts[0] in {".claude", ".codex", ".github", ".agents"}:
        if file.parts[1] in {"agents", "commands", "prompts", "skills", "hooks"}:
            return True
    if name in {"gradlew", "makefile", "cmakelists.txt", "dockerfile", "jenkinsfile", ".gitignore",
                ".gitattributes", ".gitmodules", ".editorconfig"}:
        return True
    if file.suffix.lower() in {
        ".kt", ".kts", ".java", ".aidl", ".gradle", ".groovy", ".pro", ".xml", ".json",
        ".properties", ".toml", ".yml", ".yaml", ".py", ".sh", ".bash", ".zsh", ".bat",
        ".cmd", ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx", ".rs", ".c", ".cc", ".cpp",
        ".h", ".hpp", ".sql", ".proto", ".graphql", ".rb", ".pl", ".ps1", ".bzl", ".cmake",
        ".lock", ".lockfile", ".conf", ".cfg", ".ini", ".aar", ".jar", ".wasm", ".go", ".swift",
    }:
        return True
    return bool({".githooks", "git-hooks", "hooks"} & set(file.parts)) and not file.suffix


def _worktrees(root):
    roots = []
    for record in _git(root, "worktree", "list", "--porcelain", "-z").split(b"\0\0"):
        fields = record.split(b"\0")
        if fields[0].startswith(b"worktree ") and not any(field.startswith(b"prunable") for field in fields):
            roots.append(Path(os.fsdecode(fields[0][9:])).resolve())
    return roots


def _android_roots(cwd):
    """Return registered Android worktrees and the subset selected by cwd."""
    cwd = Path(cwd).resolve()
    for folder in (cwd, *cwd.parents):
        main = folder / "nova-wallet-android"
        if (main / ".git").exists():
            roots = _worktrees(main)
            if cwd == folder:
                return roots, roots
            return roots, [root for root in roots if cwd == root or root in cwd.parents]
    # Linked checkouts can live outside the workspace or have an arbitrary name.
    for folder in (cwd, *cwd.parents):
        if (folder / ".git").exists():
            roots = _worktrees(folder)
            if roots and roots[0].name == "nova-wallet-android":
                return roots, [root for root in roots if cwd == root or root in cwd.parents]
            break
    return [], []


def _entries(root, kind, head, paths):
    if not paths or (kind == "head" and not head):
        return {}
    args = ["ls-tree", "-r", "-z", head] if kind == "head" else ["ls-files", "--stage", "-z"]
    result = {}
    for start in range(0, len(paths), 200):
        raw = _git(root, *args, "--", *paths[start:start + 200])
        for line in raw.split(b"\0"):
            if line:
                header, path = line.split(b"\t", 1)
                mode, second, third = header.decode().split()
                if kind == "index" and third != "0":
                    raise ValueError(f"Unresolved index conflict: {os.fsdecode(path)}")
                result[os.fsdecode(path)] = [mode, third if kind == "head" else second]
    return result


def _read_blob(stream, hasher=None):
    """Keep UTF-8 text for patch rendering. Hash binary assets without retaining their bytes."""
    text = []
    decoder = codecs.getincrementaldecoder("utf-8")()
    for chunk in iter(lambda: stream.read(64 * 1024), b""):
        if hasher is not None:
            hasher.update(chunk)
        if text is not None:
            if b"\0" in chunk:
                text = None
            else:
                try:
                    text.append(decoder.decode(chunk))
                except UnicodeDecodeError:
                    text = None
    if text is None:
        return None
    try:
        text.append(decoder.decode(b"", final=True))
    except UnicodeDecodeError:
        return None
    return "".join(text)


def _working_blob(root, path, algorithm, known, texts):
    file = root / path
    # A tracked directory can be replaced with a symlink. Never descend through it.
    if file.parent.resolve() != file.parent:
        return None
    try:
        info = file.lstat()
    except (FileNotFoundError, NotADirectoryError):
        return None
    if stat.S_ISLNK(info.st_mode):
        target = os.fsencode(os.readlink(file))
        stream, size, mode = io.BytesIO(target), len(target), "120000"
    elif stat.S_ISREG(info.st_mode):
        stream, size = file.open("rb"), info.st_size
        mode = "100755" if info.st_mode & stat.S_IXUSR else "100644"
    elif stat.S_ISDIR(info.st_mode) and (file / ".git").exists():
        return ["160000", _git(file, "rev-parse", "HEAD").decode().strip()]
    else:
        return None
    hasher = hashlib.new(algorithm, f"blob {size}\0".encode())
    with stream:
        text = _read_blob(stream, hasher)
    oid = hasher.hexdigest()
    if oid not in known and text is not None:
        texts[oid] = text
    return [mode, oid]


def capture(cwd: Path, *, baseline=None) -> dict:
    """Capture all reviewable deliverables; clean files remain represented by their Git tree."""
    registered, selected = _android_roots(cwd)
    result = {"roots": {}, "worktrees": [str(root) for root in registered], "refs": [], "texts": {}}
    if selected and baseline is not None:
        previous = set(baseline.get("worktrees", baseline["roots"]))
        selected = [root for root in registered if root in selected or str(root) not in previous]
    roots = [root for root in selected if root.is_dir()]
    if not roots:
        return result
    result["refs"] = sorted(set(_git(roots[0], "for-each-ref", "--format=%(objectname)").decode().splitlines()))
    algorithm = _git(roots[0], "rev-parse", "--show-object-format").decode().strip()
    for root in roots:
        try:
            head = _git(root, "rev-parse", "--verify", "HEAD").decode().strip()
        except subprocess.CalledProcessError:
            head = None  # An unborn branch.
        raw = _git(root, "status", "--porcelain=v1", "-z", "--no-renames", "--untracked-files=all")
        paths = sorted(os.fsdecode(row[3:]) for row in raw.split(b"\0") if row and _reviewable(os.fsdecode(row[3:])))
        tree = _entries(root, "head", head, paths)
        index = _entries(root, "index", head, paths)
        dirty = {}
        for path in paths:
            known = {value[1] for value in (tree.get(path), index.get(path)) if value}
            work = _working_blob(root, path, algorithm, known, result["texts"])
            dirty[path] = [index.get(path), work]
        branch = _git(root, "rev-parse", "--abbrev-ref", "HEAD").decode().strip() if head else None
        result["roots"][str(root)] = {"head": head, "branch": branch, "dirty": dirty}
    return result


def _base_for_new(root, head, baseline):
    if not head:
        return None
    refs = set(baseline["refs"])
    refs.update(state["head"] for state in baseline["roots"].values() if state["head"])
    if head in refs:
        return head
    # A new task worktree may branch from an existing release branch. Exclude all
    # old reachable history, then use the first new first-parent commit's parent.
    revisions = "\n".join([head, *("^" + ref for ref in sorted(refs))]) + "\n"
    new = _git(root, "rev-list", "--first-parent", "--stdin", data=revisions.encode()).splitlines()
    if not new:
        return head
    parents = _git(root, "show", "-s", "--format=%P", new[-1].decode()).decode().split()
    return parents[0] if parents else None


def _changed_states(baseline, current):
    changed = {}
    for root, after in current["roots"].items():
        before = baseline["roots"].get(root)
        if before is None:
            before = {"head": _base_for_new(root, after["head"], baseline), "dirty": {}}
        old_head = before["head"]
        switched_base = ("branch" in before and before["branch"] != after.get("branch")
                         and old_head != after["head"])
        if switched_base:
            before = {**before, "head": _base_for_new(root, after["head"], baseline)}
        paths = set(after["dirty"])
        if before["head"] != after["head"]:
            if before["head"] and after["head"]:
                names = _git(root, "diff", "--no-renames", "--name-only", "-z", before["head"], after["head"])
            else:
                names = _git(root, "ls-tree", "-r", "-z", "--name-only", before["head"] or after["head"])
            paths.update(os.fsdecode(p) for p in names.split(b"\0") if p and _reviewable(os.fsdecode(p)))
        # For another existing base, compare only its task commits and current
        # dirty files. An old branch's stashed changes do not belong to this task.
        if not switched_base or old_head == before["head"]:
            paths.update(before["dirty"])
        paths = sorted(paths)
        old = _entries(root, "head", before["head"], paths)
        dirty = before["dirty"]
        if switched_base and old_head != before["head"]:
            original = _entries(root, "head", old_head, sorted(set(dirty) & set(paths)))
            dirty = {p: values for p, values in dirty.items() if original.get(p) == old.get(p)}
        new = _entries(root, "head", after["head"], paths) if before["head"] != after["head"] else old
        files = {}
        for path in paths:
            old_index, old_work = dirty.get(path, [old.get(path)] * 2)
            new_index, new_work = after["dirty"].get(path, [new.get(path)] * 2)
            layers = {}
            if new_work != old_work:
                layers["working"] = [old_work, new_work]
            # Staging the pre-task working copy alone introduces no new code. If
            # staged bytes differ from both working copies they need their own review.
            if new_index != old_index and new_index != old_work and new_index != new_work:
                layers["staged"] = [old_index, new_index]
            # A task commit can also be hidden by a subsequent staged reversion.
            committed = new.get(path)
            if committed != old.get(path) and committed not in (old_index, old_work, new_index, new_work):
                layers["committed"] = [old_work, committed]
            if layers:
                files[path] = layers
        if files:
            changed[root] = files
    return changed


class TaskDiff:
    """Paths, identity and lazily rendered patch from one comparison of two snapshots."""

    def __init__(self, baseline, current):
        self._baseline = baseline
        self._current = current
        self._states = _changed_states(baseline, current)
        self.paths = {root: sorted(files) for root, files in self._states.items()}
        self.has_code = any(
            _code(path) or any(blob and blob[0] == "100755" for pair in layers.values() for blob in pair)
            for files in self._states.values() for path, layers in files.items()
        )
        self.fingerprint = hashlib.sha256(json.dumps(self._states, sort_keys=True).encode()).hexdigest()

    def patch(self):
        return _render_patch(self._states, self._baseline, self._current)


def compare(baseline, cwd: Path, *, current=None) -> TaskDiff:
    if current is None:
        current = capture(cwd, baseline=baseline)
    return TaskDiff(baseline, current)


def changes(baseline, cwd: Path, *, current=None) -> dict:
    return compare(baseline, cwd, current=current).paths


def fingerprint(baseline, cwd: Path, *, current=None) -> str:
    return compare(baseline, cwd, current=current).fingerprint


def _text(root, blob, snapshot):
    if blob is None:
        return ""
    oid = blob[1]
    if oid in snapshot["texts"]:
        return snapshot["texts"][oid]
    if blob[0] == "160000":
        return "Subproject commit " + oid + "\n"
    with subprocess.Popen(["git", "-C", str(root), "cat-file", "blob", oid], stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL) as git:
        text = _read_blob(git.stdout)
        return text if git.wait() == 0 else None


def patch(baseline, cwd: Path, *, current=None) -> str:
    """Render task-only changes, including index-only content and pre-dirty files."""
    return compare(baseline, cwd, current=current).patch()


def _render_patch(states, baseline, current):
    result = []
    for root, files in states.items():
        for path, layers in files.items():
            for layer, (old, new) in layers.items():
                result.append(f"diff {layer} {root} {json.dumps(path, ensure_ascii=False)}\n")
                result.append(f"{old or '/dev/null'} -> {new or '/dev/null'}\n")
                a, b = _text(root, old, baseline), _text(root, new, current)
                if a is None or b is None or "\0" in a or "\0" in b:
                    result.append("Binary contents changed\n")
                    continue
                lines = difflib.unified_diff(a.splitlines(keepends=True), b.splitlines(keepends=True),
                                             "a/" + path, "b/" + path)
                for line in lines:
                    result.append(line if line.endswith("\n") else line + "\n\\ No newline at end of file\n")
    return "".join(result)
