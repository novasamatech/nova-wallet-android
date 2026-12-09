# Maintaining project instructions

## One source of truth

AGENTS.md is the small entry point; CLAUDE.md contains only `@AGENTS.md`.
Read the shared entry and the relevant sections of each routed topic. Keep the common reading path small for both clients.
Keep root AGENTS under 100 lines / 8 KiB. When it grows, move detail to an existing topic, not another summary.
Keep general topics under 12 KiB each; domain-heavy Bittensor constraints have a 20 KiB budget.
The instruction checker also measures the entry plus required workflow sections and the combined transaction-screen route. When a route grows, move domain-only details to a linked section or merge duplicates. Keep financial and state safeguards where their callers need them. Both clients and their reviewer prompts link to the same owning rule.

## User feedback → durable rule

For a user correction or a confirmed reviewer finding, trace the issue to its caller and distinguish four cases:

- An established rule was missed. Show the existing rule and the missed check. Improve its route or acceptance example when that would have caught the failure. Keep one authoritative rule.
- A verified gap applies to future tasks. During an authorized change, update its owning topic with the trigger, the expected behavior and a small example. Add a reliable executable check when one exists. Use links from the workflow and client adapters.
- The choice belongs to this feature, or the user changed a decision. Keep the requirement with that task. Ask for approval before turning a preference or a disputed finding into a general convention, or extending the authorized scope.
- A proposed rule also rejects valid neighboring code. Narrow it or discard it. Verify the correction against a failure case and a valid control. For example, a stale conditional write needs an explicit outcome, an optional callback can be absent, and formatting duration belongs in a duration formatter.

During read-only work propose changes for discussion and leave the files untouched. For authorized instruction changes, run the checker, verify the referenced example and report the learning decision in the [task handoff](workflow.md#handoff). Personal or global rules require separate authorization.

## Sources and conflicts

Current explicit user direction wins over repository conventions. Written current conventions win over
legacy example quirks; record narrow exceptions in the owning domain topic.
If two current written rules disagree and affect behavior, show the conflict and request the missing decision.
A master example is evidence for its stated aspect only, not “copy this file verbatim”.
Reference candidates remain proposed until approved by the user. Record source revision and exclusions.
Do not refresh reference patterns from Bittensor or another experimental feature implicitly.
During this baseline, master is the code-style source and RC is the source of existing explicit rules.

## Evolution

Only add a nested AGENTS when a directory has durable, genuinely local rules; avoid a forest of overrides.
Keep examples outside the root. Remove stale counts, versions and duplicate prose; link to executable config.
When renaming/removing docs, update routes and links, run the checker and review the resulting read paths.
Use [the migration record](migration.md) to audit the initial move; it is history, not a second rulebook.

When changing shared review behavior, exercise both clients through their ordinary task entry points. Include a seeded architectural or style mistake, a valid implementation and a read-only interaction. Keep the exact diff and reviewer outcome for each case. Report separately which checks ran in the client and which used local fixtures.
