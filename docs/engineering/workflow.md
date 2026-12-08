# Delivery workflow

## Author checks

**Scope.** Identify the deliverable and the decisions approved for this step. A request to present a plan ends with that plan. Inspection and read-only research can inform it. Give implementation agents work only after the user authorizes implementation. An implementation request with an explicitly requested plan checkpoint has the same boundary.

**Before editing.** Find an existing implementation by behavior, trace its real caller, owner and registration, and inspect the shared contract. Use current master for project-wide architecture, the same module for declaration style, and the [pinned screen reference](reference-patterns.md#historical-screen-references) for screen contracts. Before the first edit of a nontrivial change, briefly name the example in the task conversation, the specific decision it settles and what will be reused. When a suitable owner is missing, give the search and the concrete reason for a new one. Opening an example alone leaves the placement decision open.

Sketch the proposed call, including inputs, return type and side effects. Trace who produces, reads, changes and resets each new state. For a claimed race or retry, identify a reachable writer and a sequence of events. Mark hypotheses and synthetic tests as such. Keep one owner for each decision. Split independent decisions into reviewable increments. Keep changes that protect one invariant together, such as recording a signed hash before broadcast. A user request for several steps together sets the scope of that increment.

**Before handoff.** Inspect the full task diff, including new files, and read changed calls in context. Check behavior, financial units and operation identity, state transitions, cancellation and retry, layer ownership, reuse, names and local style. Apply a correction to other affected callers in scope. Check the relevant failure and normal paths. Use the [testing guide](testing.md#evidence-by-risk) for verification and distinguish tests, build, device and live evidence. Each delegated block gets the same author checks before integration.

## Independent review

Every user task that changes code gets a fresh, read-only reviewer who did not author the work. Tests, hooks and executable configuration count as code. Pure prose or documentation updates use focused verification. An independent read can be requested or added for significant risk. A task can contain many edits. Review the complete task before the final handoff. Both Codex and Claude use this contract. A task-specific explicit user instruction about review takes precedence.

**Review assignment.** Start a fresh reviewer without the author's conversation or earlier review conclusions. Supply only the repository/worktree, task goal and explicit user constraints, base revision and final snapshot or patch. Include committed, staged, unstaged and untracked task changes in that boundary. Identify unrelated changes only when needed to preserve them. The author must not prescribe files, classes, call paths, suspected defects, examples or a checklist to inspect. The reviewer derives the complete changed-file inventory, reads the diff, finds the applicable project rules and follows dependencies and callers independently. Existing test results are evidence available after that inspection; they do not establish correctness. On recheck, provide the resulting snapshot and finding IDs without limiting review to those findings.

The complete task diff remains the review scope even when a specialist pass is also required. A clean verdict must come from the reviewer's own assessment of behavior, architecture and project conventions. An author self-check, an implementation worker, lint, document validation and a hook exit status each provide a different kind of evidence.

**Reviewer’s remit.** Review strictly, including small deviations from applicable instructions. Report every grounded violation, including naming, declaration layout, unnecessary complexity and missed reuse; assign proportional severity. Passing tests or working behavior never excuse a rule violation. For example, a working screen can still violate the prescribed subscription contract. Assess local code style, reuse of existing contracts and architectural ownership. Read a changed signature as a caller would. For Kotlin, check changed declarations and each injected dependency name against the [local style rules](code-style.md#kotlin-declarations). Locate the concrete analogue, show what decision its owner makes, and trace new state through its real writers and consumers. Use the [absence rule](data-and-state.md#absence-and-state) when an outcome or mode hides behind a nullable value. For financial, signing, authentication, migration or complex concurrency changes, add a specialist pass over the risky paths and their invariants. The style, reuse and architecture reviewer still covers the complete task diff. Keep proposals inside the task and preserve intentional user decisions. Omit stylistic preferences without a project rule or comparable caller, speculative abstractions and races without a reachable writer. For a clean result, name the concrete callers or comparisons checked.

**Findings and closure.** Give severity, file and line, actual caller or triggering scenario, consequence, applicable rule or analogous code and a minimal correction. Distinguish a confirmed defect, an evidence gap and a preference requiring a product or convention decision. Return the reviewed snapshot and scope even if clean. The author fixes confirmed issues within scope, reruns affected checks and returns the new diff to the reviewer for verification. Record the reason for dismissing an unsupported finding or deferring a decision. Later changes to reviewed code need verification on the resulting snapshot. A blocked review leaves the task pending. Report the specific blocker. Financial, signing, security, migration and public contract changes still require the appropriate human review before release.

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
