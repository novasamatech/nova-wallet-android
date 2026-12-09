# Delivery workflow

## Author checks

**Scope.** Identify the approved deliverable and decisions. A plan request or explicit plan checkpoint ends with the plan; read-only research may inform it. Assign implementation agents only after implementation is authorized.

**Before editing.** Find an implementation by behavior; trace its caller, owner, registration and shared contract. Use current master for architecture, the same module for declaration style, and [pinned references](reference-patterns.md#historical-screen-references) for screen contracts. Before nontrivial edits, tell the user which example settles placement and what is reused. Justify a new owner with the search and concrete gap.

Sketch inputs, return type and side effects. Trace state producers, readers, writers and resets. Ground races/retries in reachable writers and event sequences; label hypotheses and synthetic tests. Give each decision one owner. Split independent decisions into reviewable increments, keeping each invariant together (e.g. hash persistence before broadcast). User-requested combined steps define the increment.

**Before handoff.** Inspect the full diff, new files and callers: behavior, financial units/identity, state transitions, cancellation/retry, ownership, reuse, names and style. Correct affected callers within scope; check normal and failure paths. Follow [testing](testing.md#evidence-by-risk), distinguishing tests/build from device/live evidence. Apply these checks to delegated work before integration.

**Analytics pass.** Check every changed user-facing behavior for event coverage. Missing coverage is a finding; add the event in the same change. Apply [analytics review](analytics.md#review) and report it separately.

## Independent review

Every code-changing task requires fresh, independent, read-only review before handoff, including tests, hooks and executable configuration. Review the complete task, not individual edits. Prose uses focused verification; independent review may be requested or added for significant risk. This applies to Codex and Claude; explicit user review instructions prevail.

**Review assignment.** Start a fresh reviewer without the author's conversation or earlier review conclusions. Supply only the repository/worktree, task goal and explicit user constraints, base revision and final snapshot or patch. Include committed, staged, unstaged and untracked task changes in that boundary. Identify unrelated changes only when needed to preserve them. The author must not prescribe files, classes, call paths, suspected defects, examples or a checklist to inspect. The reviewer derives the complete changed-file inventory, reads the diff, finds the applicable project rules and follows dependencies and callers independently. Existing test results are evidence available after that inspection; they do not establish correctness. On recheck, provide the resulting snapshot and finding IDs without limiting review to those findings.

Specialist passes do not narrow the full-diff review. A clean verdict requires the reviewer's own behavioral, architectural and convention assessment. Author/implementation-worker checks, lint, document validation and hook status are different evidence.

**Reviewer’s remit.** Review strictly, including small deviations from applicable instructions. Report every grounded violation, including naming, declaration layout, unnecessary complexity and missed reuse; assign proportional severity. Passing tests or working behavior never excuse a rule violation. For example, a working screen can still violate the prescribed subscription contract. Assess local code style, reuse of existing contracts and architectural ownership. Read a changed signature as a caller would. For Kotlin, check changed declarations and each injected dependency name against the [local style rules](code-style.md#kotlin-declarations). Locate the concrete analogue, show what decision its owner makes, and trace new state through its real writers and consumers. Use the [absence rule](data-and-state.md#absence-and-state) when an outcome or mode hides behind a nullable value. For financial, signing, authentication, migration or complex concurrency changes, add a specialist pass over the risky paths and their invariants. The style, reuse and architecture reviewer still covers the complete task diff. Keep proposals inside the task and preserve intentional user decisions. Omit stylistic preferences without a project rule or comparable caller, speculative abstractions and races without a reachable writer. For a clean result, name the concrete callers or comparisons checked.

**Findings and closure.** Give severity, file/line, caller or trigger, consequence, rule/analogue and minimal correction. Distinguish defects, evidence gaps and decisions. Return scope and snapshot even if clean. Fix confirmed in-scope issues, rerun affected checks and obtain reviewer verification of the resulting diff, including later edits. Explain dismissed findings and deferred decisions. Blocked review leaves the task pending; name the blocker. Financial, signing, security, migration and public-contract changes require appropriate human review before release.

## Handoff

Summarize the result and checks actually run, including remaining verification gaps. End the report on a task subject to independent review with two short blocks in the user’s language. Use the following headings in Russian:

- **Проверка валидатора** — name the independent reviewer and the reviewed scope or snapshot. Keep the reviewer’s finding IDs through rechecks. Give one brief problem → correction and recheck per finding, including any still open. Report a clean pass plainly. Distinguish unresolved findings and a blocked or skipped review.
- **Что решили закрепить в инструкциях** — list the reusable findings selected for instructions and their status: added (link the owning rule), already covered (say where the existing check was missed), or proposed for approval. When there is no reusable finding, say so in one line.

Follow [instruction maintenance](instruction-maintenance.md) to decide which findings justify a rule change.

## Commits and Jira tasks

Jira links a commit to a task only when the task key (`NW-1234`) is in the commit message, branch name or
pull request; work without a key is invisible on the task. This section decides what a commit message
contains. It does not authorize committing: the root authorization rule still applies.

Before the first commit of a piece of work, find its task from the first source that answers:

1. The user named a task in this conversation (a key, a Jira link, "this is for NW-1234").
2. The branch name contains a key (`fix/nw-2516-amount-comma`).
3. Otherwise ask once: "Is there an NW task for these changes?" Accept a key, "no task", or several tasks
   (then ask which change belongs to which).

Do not take the key from earlier commits on the branch: long feature branches carry many tasks. Do not guess
a key from a similar-sounding task or invent one. If a Jira tool is available, show the task summary for
confirmation. Keep the answer for follow-up commits on the same work; ask again when the work moves to a
different bug or feature.

- Put the key first in the subject: `NW-2516 Keep the comma in amount and slippage inputs`.
- One commit, one task. Split a change that covers two tasks; list both keys only when it cannot be split.
- For a confirmed "no task", commit without a key or placeholder. If the change fixes an unfiled bug, say so
  once so the user can decide whether it needs a ticket.
- Never add Jira smart-commit commands (`#close`, `#comment`, `#time`, any `#word` after a key): they change
  the ticket. Do not amend, reword or rebase existing commits to add a key unless asked.
- No key and no question for merge commits, localization pulls, version or dependency bumps and CI-only changes.
- A new task branch carries the key after the prefix (`fix/nw-2516-amount-comma`). A pull request names every
  task it covers: in the title for one task, as a list in the description for several.
