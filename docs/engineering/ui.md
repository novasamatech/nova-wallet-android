# UI, navigation and resources

Use Android Views + ViewBinding and established project components. Read each component's behavior before wrapping it.

## Reuse and formatting

Before creating a component or formatting implementation, inspect analogous screens and shared components. Use existing balance formatters rather than raw decimal strings. Match placeholders to the data type: an address identicon is not a fallback for a token or chain logo. For a title-and-search header, check `common/view/TitledSearchToolbar` first.

When applying TextAppearance during view binding, preserve the text's semantic color: use the existing Secondary style variants for captions and fiat values. A base text appearance can overwrite the color declared in layout XML; check the final bound style, not only the XML attributes. Validator labels and Est. APY captions remain secondary while only the percentage uses its positive or negative color.

Use injected `FiatFormatter` for fiat amounts, not deprecated `formatAsCurrency` extensions. Read native-token symbols and precision from the actual chain asset; never hardcode display tickers in Kotlin, runtime XML text, or string resources. This includes rates, amount presets, currency switches, and descriptions; pass symbols as formatting parameters. Subnet-token symbols come from subnet metadata, not the native asset.

Define chart-formatting extension points as named interfaces alongside the shared chart component rather than exposing formatting lambdas. Keep feature-specific formatting implementations outside the shared chart code.

Reuse `ExternalActions.showAddressActions` and `setupExternalActions` for address information: they provide the standard sheet with copying and explorer actions. In selection lists, the information action must not also select the row or confirm the selection.

Use the standard `RadioButton` with `wrap_content` dimensions, following existing selection screens. Fixed bounds copied from a design can clip the theme drawable; do not shrink the control's bounds to match the visible circle.

## Resource ownership and localization

Keep resource values in `common/src/main/res/values`, including values used by only one feature. Define colors in `common/src/main/res/values/colors.xml`; do not create feature-local `colors.xml` files. When changing such definitions within a task, move them to `common` and preserve their names and values.

Keep string resources in `strings.xml`, not feature-specific resource files. During feature development, add source strings only to `common/src/main/res/values/strings.xml`. Do not add manual translations to locale-specific resources: translations are handled by the established pre-release pipeline.

## Tables inside cards

When a `TableView` is inside a card with its own background, disable the table background with `app:showBackground="false"`. Setting `android:background` is insufficient because the component overrides it during construction. Do not introduce nested containers absent from the design.

Use `TableView` to own row separators, including expandable row groups, so the final visible row has no trailing divider. A plain `LinearLayout` does not disable `TableCellView` legacy dividers; `shouldDrawDivider` alone does not hide a divider that was already made visible during attribute initialization.

## Sectioned lists

Sections belonging to one selection list must scroll together in one `RecyclerView`, including their headers and rows. Do not pin the first section or its card above the list without an explicit requirement. Reuse `common/list/GroupedListAdapter` and `toListWithHeaders`, with separate view types for distinct row types. A search header may remain pinned.

Show initial list loading in the list content area, not above its controls. Reuse `CustomPlaceholderAdapter` and existing shimmer shapes for skeleton rows; replace placeholders with the real grouped content when loading completes, and stop showing them on failure.

## Navigation

Screens, history and new operations use `selectedMetaAccountFlow()` / `getSelectedMetaAccount()` through existing account dependencies. Never pass the current `metaAccountId` through navigation; Swap History needs no account payload. Follow [BalanceDetailViewModel](../../feature-assets/src/main/java/io/novafoundation/nova/feature_assets/presentation/balance/detail/BalanceDetailViewModel.kt): switch account-dependent reads with selection and discard obsolete results. Persisted operation ownership and explicit account-management targets are distinct from selecting the current account; preserve those identities.

Staking deep links carry an optional chain-asset target in the dashboard Fragment arguments. Wait until that asset is present and its staking sync has settled before deciding between existing-position details and starting staking. Consume the target before navigation and cancel pending automatic navigation when the user chooses a destination manually.

Every ViewModel receives all of its navigation inputs in **one typed Parcelable screen payload**, even for a single ID. Bind that payload once at the screen component and inject it into the ViewModel. Services and interactors remain ordinary constructor dependencies. A screen without navigation inputs needs no argument object.

Keep domain IDs independent of Android parcel serialization. For a string-backed ID, the payload can carry the string and the receiving ViewModel reconstructs the domain value.

Always pass the payload through the shared [PayloadCreator](../../common/src/main/java/io/novafoundation/nova/common/utils/PayloadCreator.kt). The destination Fragment declares `companion object : PayloadCreator<ScreenPayload> by FragmentPayloadCreator()`. The navigator calls `ScreenFragment.createPayload(payload)`. The Fragment reads `payload<ScreenPayload>()` and passes it to the component factory. Use the same contract when adding an input to an existing screen. A restored screen reads the original arguments.

When only one destination needs extra information, wrap the shared operation payload in a destination-specific payload. Create stable IDs when opening that destination so rotation and process recreation reuse them. Confirmation reconstructs the supplied operation data or identity, preserving captured terms and ownership without a redundant current-account argument. Selector results return through the existing communicator. Editable UI state and repository caches stay with their owners.

Preserve navigation XML organization: keep the leading include block together, group global actions with actions and related destinations together, and do not prepend feature nodes ahead of includes. Match neighboring XML indentation, place attributes on separate lines, and separate sibling declarations with blank lines.

## Screen and state binding

Reuse BaseFragment and its binder, injection, initViews and subscribe hooks. Check the base delegate
for actual lifecycle order; do not infer execution order from the order of method declarations.
Use existing observers, BaseListAdapter/GroupedListAdapter, SingleItemAdapter and ConcatAdapter.
Return selections through InterScreenCommunicator; navigation implementations and graphs belong to app.

Within staking, inspect `StakeStatusView` / `StakeStatusModel` and `Widget.Nova.StakingStatus` first;
master uses these in `item_dashboard_has_stake.xml`. Do not replace a status badge with a colored
subtitle just because it is quicker. Outside staking, use an existing accessible counterpart rather
than importing another feature's implementation. Inspect the widget and bound state first.
For loading/error/empty/value rendering also read [data and state](data-and-state.md).

When the ViewModel must wait for a user choice from a dialog or bottom sheet, use `ActionAwaitableMixin`
from the injected factory. Call `awaitAction(payload)` and continue in the same coroutine. The Fragment
responds with `onSuccess` for a selection or `onCancel` when the user dismisses the dialog without one.
Guard against repeated taps when they could replace an active request. For example, track the active
request with a `Job` and cancel it on leaving the screen. Dismiss a manually managed sheet in
`onDestroyView` when the Fragment owns it.

Preserve accessibility, touch targets, font scaling, insets and long/localized content. Use resources
for dimensions/styles where shared; do not shrink RadioButton bounds to imitate a screenshot.
Constrain a control's ripple to its visible shape with an explicit mask and the existing pressed-state
color. Do not put a borderless foreground on a larger rectangular touch container around a circular
button. When the touch target exceeds the visible button, keep the ripple on the shaped child and
forward the parent's pressed/focused state with `duplicateParentState`. Check pressed and held states,
not only the idle appearance.
For requested iOS parity, inspect the explicit iOS source/design first and map behavior to existing
Android widgets; do not infer parity from a screenshot or claim it without evidence.
Check the screen after binding: TextAppearance and custom widgets can override XML attributes.
