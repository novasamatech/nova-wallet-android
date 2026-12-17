# Code style and focused refactoring

## Kotlin declarations

Read .editorconfig and the current Gradle lint configuration; they are the executable formatting baseline.
The root ktlint task uses Android rules and scans main and unit-test sources, not androidTest. Do not introduce a second formatter.
Do not reorder imports or rename files just to enforce rules disabled by this project. Do not chain calls from a parenthesized `if`/`when` expression; select the value into a descriptively named variable, then apply the call chain.
Context receivers are already used; do not migrate language features as incidental cleanup.

For a declaration’s name, spacing and layout, compare a similar declaration in the same module. Use the established master convention where no local example fits.

Give each independent Kotlin class or interface its own file named after the type.
Variants of a sealed type and private implementation details may stay nested in their owner.

Use existing numeric sign extensions (`isPositive`, `isNegative`, `isZero`, `isNonNegative`, and `isNonPositive`) instead of inline `signum()` comparisons or local duplicates. Respect their existing property/function syntax for each numeric type. Apply the established project conventions proactively when reviewing nearby code, not only to explicitly reported lines.

Name classes and functions for their purpose. For every value you name, including local variables, properties, function parameters, and lambda parameters, choose the shortest name that makes its role clear where it is used. When two values represent the same concept in different roles, make that distinction visible in the names. For example, in `submission.copy(state = newState)`, `submission.state` is the current state and `newState` is the requested state. During review, read the expression at the point of use and rename any value whose role you have to look up.

Use PascalCase for Kotlin object declarations, including every `data object` in a sealed hierarchy. When converting an enum to a sealed type, rename its former entries accordingly. See [GetAssetOption](../../feature-wallet-api/src/main/java/io/novafoundation/nova/feature_wallet_api/domain/model/GetAssetOption.kt).

Name injected dependencies by their role at the call site. Repository parameters and properties must end in the full word `Repository`, as in `accountRepository` and `orderRepository`. Apply the same naming pattern to other dependencies, such as `chainRegistry` and `amountConstraints`. See [CreateGiftInteractor](../../feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/domain/CreateGiftInteractor.kt).

Use the shared `Urls.hostOf()` helper for the host of an already validated URL. Resolve it in the owner
of URL handling and pass the host to presentation when needed. `Urls.domainOf()` returns the URL authority,
which can include a port. Keep any fallback for invalid URLs explicit at the input boundary.

Make protocol units explicit in names (for example, raw u16 commission versus a decimal commission rate). Use named protocol constants or standard numeric bounds instead of unexplained literals, and keep unit conversions in focused helpers. Preserve wire-field names at the API/storage boundary; use descriptive domain terminology beyond it.

Keep domain invariants in their owning types. Do not repeat constructor range checks in callers; handle construction failures at the input boundary according to the existing error policy, preserving whether invalid entries are skipped or the whole input is rejected.

Separate class property declarations with a blank line, following existing ViewModel references. Apply this to both single-line properties and multi-line flow declarations.

Order class members as properties, init blocks, then functions. Do not interleave methods or init blocks with property declarations. When moving init blocks, check initialization dependencies and side effects first; preserve property initialization order and the relative order of multiple init blocks.

For calls with multiple arguments that include a lambda or are followed by a trailing lambda, put each parenthesized argument on its own line. Keep the closing parenthesis on a separate line; do not compress such calls just because they fit the line-length limit.

Put successive transformation calls in a method chain on separate lines when this improves readability. Keep short expressions, simple property access, and short predicate calls together; do not mechanically split expressions such as `finalizedBlock(chainId).number` or `hash.equals(transactionHash, ignoreCase = true)`. Keep a short call and its arguments on one line when they fit naturally. When an `if` condition contains a multi-line collection predicate or nested transformation, extract a descriptively named Boolean before the `if` so the control flow remains immediately visible.

Separate fetching a remote response from transforming its contents. Extract nested transformations and error handling into focused, named functions. Use the existing `mapAsync` helper for concurrent collection mapping instead of manually combining `async` and `awaitAll`; preserve required concurrency limits and cancellation propagation.

Do not repeat filtering already guaranteed by a backend resource contract. Verify that contract before removing a filter; keep client-owned validation, such as address decoding and on-chain eligibility checks.

Reuse a type when multiple callers within a layer share the same concept. For sealed types, declare
properties that are part of every variant's contract on the sealed type itself. Give analytics event
classes and their property enums distinct names, independent of the event's wire name.

Model finite UI choices with enums or sealed types instead of magic integers. Keep semantic options such as `MAX` distinct from numeric amounts; do not encode them as a sentinel amount such as zero or rely on enum ordinals.

Refactor to solve a concrete correctness, ownership, consistency, duplication, testability, or complexity problem, not personal stylistic preference. Inspect existing implementations first. Keep authoritative state in one place and derive dependent values; inject dependencies rather than constructing them inside consumers. Distinguish unavailable data from zero or empty data, and do not disguise mocks or incomplete integrations as working functionality.

For every temporary implementation, model, query or workaround, add a nearby `TODO(<issue key>)` when introducing it or identifying it during changes. State the current limitation, the condition for removal, and what to remove or replace. This includes preview-only paths.

Prioritize operation correctness, then state and error handling, then architecture and duplication, then readability. For each change, identify the problem, the intended improvement, and the verification. Separate behavior changes from behavior-preserving refactoring. Avoid unrelated cleanup and speculative abstractions in `common`.

Name arguments in multi-field constructors: `Payload(swapId = id, stepId = step)`.

Use named Boolean arguments when the meaning is not obvious at the call site. Give compound conditions descriptive names and keep their domain reasons explicit; the receiving field must describe the full condition.

Prefer named models for meaningful requests and load results over positional `Pair`/`Triple` values. Use scope functions for short transformations; keep validation, mutation and operation sequencing explicit. Do not manufacture zero-valued data merely to call a formatter and erase the result afterwards.

## Exception contracts

Declare expected failures that can escape a Kotlin function with `@Throws(SpecificException::class)`, including validation failures that callers must handle. Use a `throws` clause in Java. Put the declaration on the interface when callers depend on it.

For each declared exception, the caller must either handle it (for example, by showing a validation error) or declare it on its own signature. If the caller translates the failure and throws a different exception, declare the translated type. Kotlin callers compile with unhandled exceptions, so trace each failure to its handler during implementation and review. [Repository and forwarding function example](../../feature-wallet-api/src/main/java/io/novafoundation/nova/feature_wallet_api/data/repository/CoinPriceRepository.kt)

Prefer `runCatching` over `try/catch` when error handling is preserved. For cleanup before rethrowing,
use `onFailure` or `onFailureInstance` followed by `getOrThrow()`. Expose `Result<T>` when callers must
handle or present failures. Require explicit consumption. Do not use
`try/finally` merely to sequence independent fallible actions: capture their results separately when all
must be attempted, and preserve failures instead of masking the earlier one. Keep `finally` for actual
resource cleanup and lifecycle guarantees. In suspend code, rethrow `CancellationException` rather than
returning it as an ordinary failure; see [Data and state](data-and-state.md).
