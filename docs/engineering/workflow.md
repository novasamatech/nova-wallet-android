# Delivery workflow

Use these passes within one task; do not ask the user to request a separate refactoring round.
Scale effort to risk. A label change does not need a design document; financial changes do need invariant tests.
Implementation/refactoring applies only to authorized change tasks. For review-only, diagnosis or explanation,
read and check the relevant code, then report findings and proposed fixes; do not edit files.
Feedback-driven instruction maintenance follows the same boundary: propose it during read-only work.

## Before implementation

1. Confirm scope, checkout and uncommitted work; read routed instructions.
2. Start with one comparable implementation from master. Trace its caller to the code that already
   makes the decision you are changing. Reuse that owner wherever the same decision is needed.
   Whenever creating or changing a screen, open the closest [historical screen reference](reference-patterns.md#historical-screen-references) before editing. Read its Fragment and ViewModel together, then the domain, repository or DI code for each layer the change touches. Inspect the pinned version even when the current screen already exists. Before carrying over a check or abstraction, identify the concrete failure it prevents for the current caller and whether an existing API already handles it.
3. Before adding a method or dependency, read the proposed call in context. What does the owner's name
   lead a caller to expect? Compare that with the method's units, return type, side effects and the layer
   that needs its result. If they differ, look for the existing owner of that work before introducing
   a helper or broadening the class name. For stateful work, identify who owns the state, how it resets
   and how failures or cancellation propagate. For a nontrivial change, sketch the main steps and the
   behavior they must preserve. Resolve routine placement choices within the task.
4. Write a short acceptance/checklist plan for nontrivial work: desired behavior, invariants, boundaries,
   verification and non-goals. Keep it in the task unless a reusable design record is needed.
5. Resolve conflicting rules or missing product choices before encoding them as new conventions.

## Implementation and verification

When asked for the “next step”, choose the smallest complete change a reviewer can accept on its own.
If the plan contains several independent decisions, implement and verify the first, then leave it for
review. Keep changes together when they enforce one invariant, such as recording a signed transaction
hash before broadcast. Use existing contracts, preserve unrelated work and include the tests for that
behavior. See [testing](testing.md).
Prefer the established solution over a novel framework; avoid both duplicated logic and unnecessary layers.

Review the final changed files and callers, not only the newly added lines, in separate passes in this order:

- **Correctness:** inputs, financial units/rounding, boundary cases, same operation at quote/sign time.
- **State/lifecycle:** one owner, explicit wallet/request identity, stale results, cancellation, retries,
  loading vs empty vs unavailable, screen recreation and navigation where applicable. Trace nullable
  values to their callers using the [absence and state rule](data-and-state.md#absence-and-state).
- **Architecture/reuse:** apply the [method ownership review](#method-ownership-review) to changed
  methods and dependencies. Check DI and existing components. Trace [repository models](architecture.md#repository-models)
  through their nested fields in both read and write calls.
- **Simplicity/readability:** read the changed calls as their caller would. Can you tell what each
  value means? Does the method belong on the object you call? What concrete problem does each added
  type solve? Use the project linter for the mechanical conventions it covers. Check names and
  responsibilities in the actual diff yourself, including other changed call sites where a previous
  review correction applies. Look for business rules hidden in lambdas, redundant state or wrappers,
  copied formatters and duplicated checks. Follow [code style](code-style.md) and
  [flow decomposition](data-and-state.md) while preserving subscription lifetime, cancellation and ordering.

For each finding, name the concrete problem, fix and verification. Refactor within scope before handoff;
separate behavior changes from behavior-preserving edits. Rerun affected checks after the last fix.
Stop when acceptance and review checks pass; do not churn working code to satisfy personal taste.

## Method ownership review

Use this prompt in self-review and in the existing independent review when a change adds a dependency,
adds a method to an existing owner, or moves a responsibility across layers.

> Read the changed signature, its implementation and its actual callers. What does the name promise,
> and what work does the caller really ask it to do? Look for behavior that belongs to an existing
> neighbor. For each concrete mismatch, cite the method and a call site, explain the consequence, and
> give the smallest correction that preserves behavior and respects the caller's module and provider
> boundaries. A rename is enough when the operations already belong together. Report a clean result
> when the contract fits.

For example, a precision rule can validate an amount. Returning an API string also makes that rule
own serialization. A formatter returning localized text to a screen already fulfills its contract.

## Independent review

For substantial or high-risk work, seek a separate review before merge/release. If delegation is authorized,
give the reviewer the task, full diff, relevant rules and test results. Include changed call sites
and ask the reviewer to form an independent judgment about ownership as well as correctness.
Without authorization or another reviewer, perform the passes above and explicitly report that independent
review remains pending. Do not label another pass by the same agent “independent”.

Human review is still needed for financial, signing, security, migrations and changed public contracts.
No instruction file can guarantee that generated code is correct.

## Handoff

State what changed, what was reused, checks actually run (and their outcome), and anything not verified.
Separate JVM/static/build evidence from device, live API, process restoration and on-chain evidence.
Do not say “all tested” when only compilation passed; do not install or submit merely to complete a checklist.
For nontrivial changes, include a short, concrete result of the structural review: which responsibilities
were separated and why, or what was reviewed with no remaining findings. Do not substitute a generic
claim that instructions were followed for this evidence.
If the user corrected a convention, follow [instruction maintenance](instruction-maintenance.md).

## Pilot / acceptance of these instructions

For a small next feature, choose its routes and reference aspects before editing. Evaluate the complete
diff with the review checklist and count concrete remaining findings, not how confidently an agent answered.
Repeat in Codex and Claude when available. Record which instructions were missed or ambiguous, improve the
owning topic, and rerun. A documentation checker alone cannot prove real agent compliance.
