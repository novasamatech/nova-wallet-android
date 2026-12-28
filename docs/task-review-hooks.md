# Independent Android review in Codex and Claude Code

The [shared workflow](engineering/workflow.md#independent-review) defines the
reviewer's scope, findings, follow-up and two handoff sections. Both clients have
a project agent called `code_reviewer`. The author delegates the review **before
replying**, after all writers finish. For Codex use the named agent type (on
hosts exposing only task names, start a fresh top-level `code_reviewer` or
`code_reviewer_<unique_alphanumeric_suffix>` for each review and explicitly
assign read-only access, the patch and the shared review contract). For Claude
Code use the Agent tool with `code_reviewer`.

## Start from a checkout or the enclosing Workspace

This branch contains the checkout adapters in `.codex/` and `.claude/`.
For a chat opened in the enclosing, non-Git NovaWallet Workspace, install the
same adapters there. From the Android checkout run:

```sh
python3 scripts/install_workspace_review.py "/path/to/NovaWallet Workspace"
python3 scripts/install_workspace_review.py --check "/path/to/NovaWallet Workspace"
```

The installer keeps the Workspace's existing instructions and hooks, adds the
Android route, installs the reviewer for both clients, and stores a local copy
of the gate and linked engineering guides under `.nova-wallet-review/`. That copy survives
branch switches in the main checkout. Rerun the installer after changing these
files. It reports conflicts with independently edited installed files.
Checkout hooks already loaded by a client can use the installed Workspace gate
if a branch switch removes the checkout scripts. Start a chat in the enclosing
Workspace when working on a branch without client adapters of its own.

Open a fresh session in the intended project. Codex project settings require a
trusted project; review and trust the installed command definitions in
`/hooks` when prompted. Changed definitions can require a new trust decision.
In Claude Code verify the project settings, agent and enabled hooks in
`/agents` and `/hooks`. Each client needs its own working account for model
reviews. A new prompt in a session that never loaded the hooks cannot attest
that the gate ran. See the [Codex hook reference](https://learn.chatgpt.com/docs/hooks)
and [Claude Code hook reference](https://code.claude.com/docs/en/hooks).

## What the gate checks

- At user prompt submission the gate records a Git baseline of the Android checkout.
  Outside the repository, it identifies the Android checkout and its linked
  worktrees. Existing dirty files have their starting contents recorded.
- When code changes, the review covers the combined changes, including related
  documentation, resources and applicable untracked files. A later change to
  any included file invalidates the earlier verdict. A documentation-only task
  uses the author's focused checks.
- At reviewer start the gate freezes that diff and gives the reviewer a private
  patch and a per-run verdict token.
  The reviewer reads the patch, full changed declarations and their callers.
- The reviewer supplies concrete evidence and ends its report with the verdict
  line requested by its hook. Only the dedicated reviewer can supply a receipt.
  The main Stop hook checks that all writers finished, the verified contents
  match the current version, and the final answer includes both sections.
  If something is missing it asks the author to continue. A failed or
  unavailable review must be reported explicitly. A stop hook is a fallback
  when the author tries to finish early; clients may already have streamed
  text, and interruption or client failure can prevent hook delivery.

After a reviewer reports findings, keep each assigned finding ID through fixes
and rechecks. In the handoff, give one short problem → fix or open decision for
each ID. A clean first review needs only the verdict and what was checked.

State is private to each local client session under
`${XDG_CACHE_HOME:-~/.cache}/nova-task-review`. A snapshot uses Git changes,
so simultaneous human or other-chat edits to the same checkout can enter its
scope. A newly registered Android worktree can also belong to another chat.
For parallel tasks, prepare their separate checkouts first and launch each chat
from its assigned checkout. Include all relevant paths in the review
assignment and preserve unrelated changes.

## Acceptance after installation

Run `python3 -m unittest discover -s scripts/tests` for the automated coverage.
Exercise both actual clients from the Workspace and from an Android checkout.
Use disposable sources and ask for a one-line rename, then a combined edit by two
writers including a new file. Confirm an independent review happened for each
request. Change code after a reviewed snapshot and verify a fresh review is
required. A question with no source change should finish without invoking a
reviewer. Verify an unavailable reviewer cannot earn a PASS.

Use the ChangeNOW examples to calibrate reviewer quality: a duplicate submission
type, a domain wrapper carrying a Room entity, or a nullable value selecting a
retry outcome should be flagged. A genuinely optional callback and a formatter
returning display text are clean controls. Inspect the actual findings and
instruction decisions, alongside the separate functional test results.
