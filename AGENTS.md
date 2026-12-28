# Nova Wallet Android

Shared entry point for Codex and Claude. Verify the active repository, branch, worktree, status and relevant diff. Preserve the user’s changes. Workspace instructions and the user’s explicit scope apply. Obtain authorization before switching branches, committing, pushing, installing builds or submitting transactions.

## Required reading

For implementation or review, read [Author checks](docs/engineering/workflow.md#author-checks) and [Independent review](docs/engineering/workflow.md#independent-review). Before returning a changed task, apply [Handoff](docs/engineering/workflow.md#handoff). A plan or read-only request permits inspection and reporting. Code and instruction edits require authorization.

## Task routes

Read the sections relevant to the decision being made. Follow specialist rules when the task touches that domain. A routed section can be read on its own. Use the full topic when the change spans its responsibilities.

| Work | Guidance |
|---|---|
| Ownership | [Layer responsibilities](docs/engineering/architecture.md#module-boundaries), [repository models](docs/engineering/architecture.md#repository-models), [ownership review](docs/engineering/architecture.md#ownership-review) |
| Dependency injection | [Wiring and process lifecycle](docs/engineering/architecture.md#dependency-injection) |
| Kotlin | [Declarations and local style](docs/engineering/code-style.md#kotlin-declarations), [expected failures](docs/engineering/code-style.md#exception-contracts) |
| Screen | [Pinned screen contracts](docs/engineering/reference-patterns.md#historical-screen-references), [navigation and payload](docs/engineering/ui.md#navigation), [screen binding](docs/engineering/ui.md#screen-and-state-binding) |
| Views and formatting | [UI components and resources](docs/engineering/ui.md) |
| State | [Nullable outcomes](docs/engineering/data-and-state.md#absence-and-state), [writers and cancellation](docs/engineering/data-and-state.md#cancellation-and-state-transitions) |
| API, cache or runtime | [Data sources, mapping and subscriptions](docs/engineering/data-and-state.md) |
| Transactions | [Amounts, fees, signing and submission](docs/engineering/transactions.md) |
| Verification | [Checks by risk](docs/engineering/testing.md#evidence-by-risk), [project commands](docs/engineering/testing.md#commands) |
| Build or CI | [Testing and setup](docs/engineering/testing.md) |
| Commission | [Swap commission design](docs/swap-service-commission.md) |
| New module or screen wiring | [Feature checklist](docs/adding-a-feature-module.md) |
| Analytics, user-facing changes, any review | [Hub and iOS checks](docs/engineering/analytics.md#shared-event-catalog), [analytics review](docs/engineering/analytics.md#review) |
| Infrastructure authentication | [Attestation and tokens](docs/engineering/infrastructure-auth.md) |
| Bittensor | [Bittensor domain constraints](docs/engineering/bittensor.md) |
| Configure or troubleshoot the review hook | [Review hooks](docs/task-review-hooks.md) |
| Commit or pull request | [Jira and commit policy](docs/engineering/workflow.md#commits-and-jira-tasks) |
| Correct a convention | [Instruction maintenance](docs/engineering/instruction-maintenance.md) |
| Audit the original migration | [Migration record](docs/engineering/migration.md) |

## Project invariants

Use existing DI, UI, validation, navigation and submission infrastructure. Keep cross-feature dependencies in API modules. Keep business decisions with their domain owner, and capture wallet identity and transaction terms explicitly. Preserve cancellation and unknown-outcome safety. English source strings are shared centrally, translations follow the localization pipeline.

Use `git show` or `git grep` to inspect master without switching branches. Written project rules override quirks in examples. Bittensor examples describe domain constraints. Ask about an unresolved product or authorization decision. Routine placement, naming and verification are the author’s responsibility.
