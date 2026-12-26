"""Session-local independent review for Codex and Claude Code lifecycle hooks."""
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shlex
import sqlite3
import subprocess
import sys
import time

import review_snapshot as snapshot


REVIEWER = "code_reviewer"
CODEX_REVIEWER_PATH = re.compile(r"/root/code_reviewer(?:_[a-zA-Z0-9]+)?")
MAX_CONTINUATIONS = 4
SNAPSHOT_ERRORS = (OSError, subprocess.SubprocessError, ValueError, RuntimeError)
HEADINGS = (
    ("Проверка валидатора", "Validator review"),
    ("Что решили закрепить в инструкциях", "Instruction updates"),
)
HANDOFF = (
    "End the handoff with two short sections: «Проверка валидатора» (or Validator review), "
    "with the verdict and findings fixed or still open and why; then "
    "«Что решили закрепить в инструкциях» (or Instruction updates), with the decision."
)
UNVERIFIED = "Independent review was not verified. Do not treat this handoff as approved."


def digest(text):
    return hashlib.sha256(text.encode()).hexdigest()


def context(event, message):
    return {"hookSpecificOutput": {"hookEventName": event, "additionalContext": message}}


def warning(message):
    return {"continue": False, "stopReason": message, "systemMessage": message}


def codex_spawn(event, field):
    """Only the runtime metadata header, never a path or role quoted in chat."""
    path = event.get(field)
    if not path:
        return {}
    try:
        with open(path, encoding="utf-8") as stream:
            line = json.loads(stream.readline(131072))
        payload = line.get("payload", {})
        if line.get("type") != "session_meta":
            return {}
        actor = event.get("agent_id") if field == "agent_transcript_path" else event["session_id"]
        if payload.get("id") != actor:
            return {}
        source = payload.get("source")
        spawn = source["subagent"]["thread_spawn"]
        if field == "agent_transcript_path" and spawn.get("parent_thread_id") != event["session_id"]:
            return {}
        return spawn
    except (OSError, ValueError, KeyError, TypeError):
        return {}


def reviewer(runtime, event, at_stop=False):
    if event.get("agent_type") == REVIEWER:
        return True
    if runtime != "codex" or event.get("agent_type") not in (None, "", "default", "general-purpose"):
        return False
    if CODEX_REVIEWER_PATH.fullmatch(event.get("agent_path") or ""):
        return True
    if at_stop:
        spawn = codex_spawn(event, "agent_transcript_path")
        return bool(CODEX_REVIEWER_PATH.fullmatch(spawn.get("agent_path") or ""))
    return False


def session_dir(runtime, session):
    cache = Path(os.environ.get("XDG_CACHE_HOME") or Path.home() / ".cache") / "nova-task-review"
    directory = cache / digest(runtime + ":" + session)
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    return directory


def state_database(runtime, session):
    path = session_dir(runtime, session) / "state.sqlite3"
    path.touch(mode=0o600, exist_ok=True)
    db = sqlite3.connect(path, timeout=60)
    db.execute("CREATE TABLE IF NOT EXISTS session (id INTEGER PRIMARY KEY, data TEXT NOT NULL)")
    return db


def new_prompt(state, event):
    text = event.get("prompt", "")
    # Codex submits a blocked Stop's reason as a synthetic user prompt.
    if state.get("continuation") and state["continuation"] == text:
        return {}
    prompt_key = [event.get("turn_id"), digest(text)]
    if state.get("prompt_key") == prompt_key and not state.get("closed"):
        return {}
    # A steer while work is running must keep code already written for this task.
    # A new request after a completed handoff starts from the current dirty tree.
    ongoing = "baseline" in state and not state.get("closed")
    cwd = state["cwd"] if ongoing else str(Path(event["cwd"]).resolve())
    try:
        baseline = state["baseline"] if ongoing else snapshot.capture(Path(cwd))
    except SNAPSHOT_ERRORS as exc:
        # Persist this outcome. Otherwise a later Stop could see the previous task's success.
        error = UNVERIFIED + " Could not capture the task baseline: " + str(exc)
        discard_patches(state.get("agents", {}))
        state.clear()
        state.update(prompt_key=prompt_key, baseline_error=error)
        return {"systemMessage": error}
    active = list(state.get("agents", {})) if ongoing else []
    findings = state.get("findings", {}) if ongoing else {}
    review_round = state.get("round", 0) if ongoing else 0
    # An updated request needs fresh receipts, but the author still owes a disposition
    # for earlier findings on this same baseline, and their IDs must stay unique.
    discard_patches(state.get("agents", {}))
    state.clear()
    state.update(cwd=cwd, baseline=baseline, prompt_key=prompt_key, task=secrets.token_hex(8),
                 agents={agent: {} for agent in active}, receipts=[], findings=findings, round=review_round, blocks=0)
    return {}


def current_scope(state):
    cwd = Path(state["cwd"])
    current = snapshot.capture(cwd, baseline=state["baseline"])
    if state["baseline"]["roots"] and not current["roots"]:
        raise ValueError("The Android checkout from task start is no longer available.")
    return snapshot.TaskDiff(state["baseline"], current)


def reviewer_context(runtime, event, run):
    script = str(Path(__file__).resolve())
    cmd = shlex.join([sys.executable, script, runtime, "diff", event["session_id"], run["token"]])
    workflow = Path(script).with_name("workflow.md")
    if not workflow.is_file():
        workflow = Path(script).parents[1] / "docs/engineering/workflow.md"
    paths = [str(Path(root) / path) for root, files in run["paths"].items() for path in files]
    text = (
        "Read the frozen task-only patch at " + run["patch"] + " (read-only CLI alternative: " + cmd + "). Changed paths: " +
        (", ".join(paths)[:1600] or "(none)") +
        ". Follow the Independent review section of " + str(workflow) +
        ". Independently review the user's task and the full diff. Include actionable findings "
        "or checks supporting the verdict. End your report with exactly one line: NOVA-REVIEW " +
        run["token"] + " PASS (or FINDINGS, or NOT RUN with the reason above)."
    )
    text += (" On FINDINGS label each new issue on a separate line, e.g. " + run["prefix"] +
             "1: concrete problem. No labels are required for a clean first review.")
    if run["prior"]:
        text += (" Recheck each earlier issue and report one line per ID: "
                 "ID FIXED: evidence, ID DISMISSED: rationale, or ID OPEN: remaining issue. Earlier issues:\n" +
                 "\n".join(key + ": " + value for key, value in run["prior"].items()))
    if not run["named"]:
        text = ("Only if assigned to independent read-only review as /root/code_reviewer or "
                "/root/code_reviewer_<alphanumeric suffix>: ") + text
    return context(event["hook_event_name"], text)


def agent_start(runtime, event, state):
    agent = event.get("agent_id")
    if not agent or agent == event["session_id"]:
        return {}
    agents = state["agents"]
    if agent in agents:
        run = agents[agent]
        return reviewer_context(runtime, event, run) if "token" in run else {}
    named = reviewer(runtime, event)
    # Some Codex hosts only expose the path/name in the finished child's metadata.
    possible = runtime == "codex" and event.get("agent_type") in (None, "", "default", "general-purpose")
    if not named and not possible:
        agents[agent] = {}
        return {}
    scope = current_scope(state)
    token = secrets.token_hex(12)
    patch = session_dir(runtime, event["session_id"]) / (token + ".diff")
    contents = scope.patch()
    with os.fdopen(os.open(patch, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "w", encoding="utf-8") as output:
        output.write(contents)
    state["round"] = state.get("round", 0) + 1
    run = {"token": token, "paths": scope.paths, "fingerprint": scope.fingerprint, "named": named,
           "patch": str(patch), "prefix": "R" + str(state["round"]) + ".", "prior": state.get("findings", {}).copy()}
    agents[agent] = run
    return reviewer_context(runtime, event, run)


def read_report(message, run):
    lines = (message or "").strip().splitlines()
    marker = re.fullmatch(r"NOVA-REVIEW " + re.escape(run["token"]) + r" (PASS|FINDINGS|NOT RUN)",
                          lines[-1].strip()) if lines else None
    if not marker or len(lines) < 2:
        return {"verdict": "INVALID", "error": "The separate reviewer did not return its required signed-off report line."}
    verdict = marker.group(1)
    if verdict == "NOT RUN":
        return {"verdict": verdict}
    new, statuses = {}, {}
    for line in lines[:-1]:
        item = re.fullmatch(r"(?:[-*] )?(R[1-9][0-9]*\.[1-9][0-9]*)(?: (FIXED|OPEN|DISMISSED))?:\s*(.+)",
                            line.strip())
        if not item:
            continue
        label, status, detail = item.groups()
        if not detail.strip() or label in new or label in statuses:
            return {"verdict": "INVALID", "error": "Each finding ID needs one distinct evidence line."}
        if status and label in run["prior"]:
            statuses[label] = status
        elif not status and label.startswith(run["prefix"]):
            new[label] = detail.strip()
        else:
            return {"verdict": "INVALID", "error": "Use the assigned IDs and status syntax for earlier findings."}
    missing = run["prior"].keys() - statuses.keys()
    if missing:
        return {"verdict": "INVALID", "error": "Reviewer omitted earlier issue(s): " + ", ".join(sorted(missing))}
    open_issues = bool(new) or "OPEN" in statuses.values()
    if (verdict == "FINDINGS") != open_issues:
        return {"verdict": "INVALID", "error": "FINDINGS needs a labeled new or OPEN issue; PASS needs all issues resolved."}
    return {"verdict": verdict, "new": new, "covered": list(statuses) + list(new)}


def discard_patches(agents):
    for run in agents.values():
        if run.get("patch"):
            Path(run["patch"]).unlink(missing_ok=True)


def agent_stop(runtime, event, state):
    agent = event.get("agent_id")
    run = state["agents"].pop(agent, {})
    discard_patches({agent: run})
    if not run.get("token") or not reviewer(runtime, event, at_stop=True):
        return {}
    result = run.get("handback") or read_report(event.get("last_assistant_message"), run)
    state.setdefault("findings", {}).update(result.get("new", {}))
    state["receipts"].append({"agent": agent, "fingerprint": run["fingerprint"], **result})
    if result["verdict"] == "INVALID":
        return {"systemMessage": "Independent review report invalid. " + result["error"]}
    return {}


def handoff_sections(message):
    # Match a section heading, including inline labels and normal Markdown headings.
    groups = []
    for pair in HEADINGS:
        labels = "|".join(re.escape(label) for label in pair)
        groups.append(re.search(r"(?im)^\s*(?:#{1,6}\s+)?(?:\*\*)?(?:" + labels +
                                r")(?:\*\*)?[\t :—–-]*(?:\*\*)?", message))
    first, second = groups
    if not first or not second or first.end() > second.start():
        return "", ""
    return message[first.end():second.start()].strip(), message[second.end():].strip()


def handoff_verdict(text):
    explicit = re.match(r"^[\s*\-]*(NOT RUN|FINDINGS|PASS)\b", text, re.I)
    if explicit:
        verdict = explicit.group(1).upper()
        # A status alone gives no indication why a review failed or what it found.
        remaining = text[explicit.end():]
        return verdict if re.search(r"[^\W\d_]", remaining) else None
    if re.search(r"\bNOT RUN\b|не\s+(?:выполнен[ао]?|запущен[ао]?|проведен[ао]?|проведён[ао]?|удалось)", text, re.I):
        return "NOT RUN"
    if re.search(r"\bPASS\b|без замечаний|замечаний нет|замечани[йя] (?:не найдено|исправлены)|пройден[ао]?", text, re.I):
        return "PASS"
    if re.search(r"\bFINDINGS\b|замечани[яей]|открыт[а-я]* замечани", text, re.I):
        return "FINDINGS"
    return None


def missing_handoff_findings(review, findings):
    addressed = set()
    for line in review.splitlines():
        item = re.fullmatch(r"(?:[-*] )?(R[1-9][0-9]*\.[1-9][0-9]*):\s*(.+?)\s*(?:→|->)\s*(.+)", line.strip())
        if item and all(part.strip() for part in item.groups()):
            addressed.add(item[1])
    return sorted(findings.keys() - addressed)


def main_stop(state, event):
    scope = current_scope(state)
    active = bool(state["agents"])
    findings = state.get("findings", {})
    needs_review = scope.has_code or bool(findings)
    if not needs_review and not active:
        state["closed"] = True
        return {}
    message = event.get("last_assistant_message") or ""
    review, instructions = handoff_sections(message)
    reported = handoff_verdict(review)
    receipts = [item for item in state["receipts"] if item["fingerprint"] == scope.fingerprint]
    receipt = receipts[-1] if receipts else {}
    actual = receipt.get("verdict")
    if actual in ("PASS", "FINDINGS") and not findings.keys() <= set(receipt.get("covered", [])):
        actual = None  # Another reviewer found new issues after this review started.
    missing = missing_handoff_findings(review, findings)
    if state.get("stop_fingerprint") != scope.fingerprint:
        state.update(stop_fingerprint=scope.fingerprint, blocks=0)

    if active:
        reason = "Wait for outstanding agents. Review the final contents once all writers have finished."
    elif actual == "INVALID":
        reason = "The independent report is invalid: " + receipt["error"] + " Request a corrected review."
    elif not actual:
        reason = ("Run the independent, read-only code_reviewer on the final changes and wait for its verdict. "
                  "If the reviewer is unavailable, explicitly report NOT RUN and its concrete cause.")
    elif actual == "FINDINGS":
        reason = ("The independent reviewer returned FINDINGS. Resolve actionable findings and obtain a fresh "
                  "review of the updated code, or report FINDINGS with what remains open and why.")
    else:
        reason = "Report the independent reviewer's actual verdict (" + actual + ") and the result."

    if missing:
        reason += (" In the first handoff section, give one line per finding in the form ID: problem → "
                   "fix or open outcome with reason. Missing: " + ", ".join(missing) + ".")
    if review and instructions and reported and not missing:
        if ((not active and actual == reported)
                or (actual in (None, "INVALID") and reported == "NOT RUN" and state["blocks"] and not active)
                or (active and reported == "NOT RUN" and state["blocks"] >= MAX_CONTINUATIONS)):
            state["closed"] = True
            return {}

    # Both workspace and repository settings can register the same event.
    stop_key = [event.get("turn_id"), event.get("stop_hook_active"), digest(message), scope.fingerprint,
                actual, sorted(state["agents"]), missing]
    now = time.time()
    if state.get("last_stop") == stop_key and now - state["last_stop_time"] < 2:
        return state["last_output"]
    if state["blocks"] >= MAX_CONTINUATIONS:
        output = warning(UNVERIFIED + " Review evidence or the required handoff is missing.")
        state["closed"] = True
    else:
        state["blocks"] += 1
        handoff = HANDOFF if needs_review else "If no code was changed when the agents finish, respond normally."
        state["continuation"] = (reason + " " + handoff +
                                 " [review gate " + state["task"] + "/" + str(state["blocks"]) + "]")
        output = {"decision": "block", "reason": state["continuation"]}
    state.update(last_stop=stop_key, last_stop_time=now, last_output=output)
    return output


def process(runtime, event):
    name = event["hook_event_name"]
    if name in ("UserPromptSubmit", "Stop") and (event.get("agent_id") or event.get("agent_type") == REVIEWER
            or (runtime == "codex" and codex_spawn(event, "transcript_path"))):
        return {}
    db = state_database(runtime, event["session_id"])
    try:
        with db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT data FROM session WHERE id = 1").fetchone()
            state = json.loads(row[0]) if row else {}
            if name == "UserPromptSubmit":
                result = new_prompt(state, event)
            elif not state or state.get("baseline_error") or state.get("terminal_warning"):
                if name == "Stop":
                    return warning(state.get("baseline_error") or state.get("terminal_warning")
                                   or UNVERIFIED + " No task baseline.")
                return {}
            elif name == "SubagentStart":
                # Another Stop hook can continue the turn after this hook allowed it to finish.
                state.pop("closed", None)
                agent = event.get("agent_id")
                try:
                    result = agent_start(runtime, event, state)
                except SNAPSHOT_ERRORS as exc:
                    if agent and agent != event["session_id"]:
                        state["agents"][agent] = {}
                    result = {"systemMessage": UNVERIFIED + " Could not freeze the review patch: " + str(exc)}
            elif name == "SubagentStop":
                result = agent_stop(runtime, event, state)
            elif name == "PostToolUse" and event.get("tool_name") == "SubagentHandback":
                run = state["agents"].get(event.get("agent_id"), {})
                if run.get("named"):
                    run["handback"] = read_report(event.get("tool_input", {}).get("message"), run)
                result = {}
            elif name == "Stop":
                # Recheck even after a successful Stop. Other hooks can independently keep working.
                state.pop("closed", None)
                result = main_stop(state, event)
                if state.get("closed"):
                    discard_patches(state["agents"])
                    if result.get("continue") is False:
                        state = {"closed": True, "terminal_warning": result["systemMessage"]}
            else:
                return {}
            db.execute("INSERT OR REPLACE INTO session (id, data) VALUES (1, ?)", (json.dumps(state),))
            return result
    finally:
        db.close()


def reviewer_diff(runtime, session, token):
    db = state_database(runtime, session)
    try:
        row = db.execute("SELECT data FROM session WHERE id = 1").fetchone()
    finally:
        db.close()
    state = json.loads(row[0]) if row else {}
    run = next((run for run in state.get("agents", {}).values() if run.get("token") == token), None)
    if not run:
        raise ValueError("This review ticket is no longer active.")
    if current_scope(state).fingerprint != run["fingerprint"]:
        raise ValueError("Task contents changed after review started. Request a fresh review.")
    return Path(run["patch"]).read_text(encoding="utf-8")


def main():
    if len(sys.argv) not in (2, 5) or sys.argv[1] not in ("claude", "codex"):
        raise SystemExit("Usage: task_review_gate.py codex|claude [diff SESSION TOKEN]")
    runtime = sys.argv[1]
    if len(sys.argv) == 5:
        if sys.argv[2] != "diff":
            raise SystemExit("Expected diff SESSION TOKEN")
        sys.stdout.write(reviewer_diff(runtime, sys.argv[3], sys.argv[4]))
        return
    event = json.load(sys.stdin)
    try:
        output = process(runtime, event)
    except (OSError, sqlite3.Error, subprocess.SubprocessError, KeyError, ValueError, RuntimeError) as exc:
        message = UNVERIFIED + " Review gate error: " + str(exc)
        if event.get("hook_event_name") == "Stop":
            output = warning(message)
        else:
            output = {"systemMessage": message}
    print(json.dumps(output, ensure_ascii=False))


if __name__ == "__main__":
    main()
