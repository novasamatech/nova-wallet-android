# Reference patterns

## Historical screen references

For new or changed screens and ViewModels, inspect the closest approved 2024–2025 example. Read the Fragment and ViewModel together, then open only the affected layers. Trace the corresponding caller in the current code before adopting the pattern. The links pin the source as it was written. To inspect a file offline, use `git show <commit>:<path>` with the commit and path from the link. Git confirms the dates, authors and contents of these revisions. It does not record how the authors produced each line.

**Receive · choose a network (October 2024).** Introduced by `antonijzelinskij` in `63bbb5b20`. The November 2024 snapshot shows how a list reacts to wallet balances. The base Fragment provides `PayloadCreator<NetworkFlowPayload>`, and the concrete Fragment binds that payload in its component. Follow `assetsFlow → receiveAssetFlow → filteredAssetFlow → WalletRepository.syncedAssetsFlow` to see how the ViewModel handles a selection, the domain filters assets, and the repository observes balances for the account. [Fragment](https://github.com/novasamatech/nova-wallet-android/blob/8e313d6b46394744e186872917074df8a3f9cdbf/feature-assets/src/main/java/io/novafoundation/nova/feature_assets/presentation/receive/flow/network/NetworkReceiveFlowFragment.kt) · [ViewModel](https://github.com/novasamatech/nova-wallet-android/blob/8e313d6b46394744e186872917074df8a3f9cdbf/feature-assets/src/main/java/io/novafoundation/nova/feature_assets/presentation/receive/flow/network/NetworkReceiveFlowViewModel.kt) · [Component](https://github.com/novasamatech/nova-wallet-android/blob/8e313d6b46394744e186872917074df8a3f9cdbf/feature-assets/src/main/java/io/novafoundation/nova/feature_assets/presentation/receive/flow/network/di/NetworkReceiveFlowComponent.kt) · [Module](https://github.com/novasamatech/nova-wallet-android/blob/8e313d6b46394744e186872917074df8a3f9cdbf/feature-assets/src/main/java/io/novafoundation/nova/feature_assets/presentation/receive/flow/network/di/NetworkReceiveFlowModule.kt) · [PayloadCreator on the base Fragment](https://github.com/novasamatech/nova-wallet-android/blob/8e313d6b46394744e186872917074df8a3f9cdbf/feature-assets/src/main/java/io/novafoundation/nova/feature_assets/presentation/flow/network/NetworkFlowFragment.kt) · [Interactor](https://github.com/novasamatech/nova-wallet-android/blob/8e313d6b46394744e186872917074df8a3f9cdbf/feature-assets/src/main/java/io/novafoundation/nova/feature_assets/domain/networks/AssetNetworksInteractor.kt) · [Asset search](https://github.com/novasamatech/nova-wallet-android/blob/8e313d6b46394744e186872917074df8a3f9cdbf/feature-assets/src/main/java/io/novafoundation/nova/feature_assets/domain/assets/search/AssetSearchUseCase.kt) · [Wallet repository](https://github.com/novasamatech/nova-wallet-android/blob/8e313d6b46394744e186872917074df8a3f9cdbf/feature-wallet-impl/src/main/java/io/novafoundation/nova/feature_wallet_impl/data/repository/WalletRepositoryImpl.kt)

**Multisig · enter call data (June 2025).** Introduced by `antonijzelinskij` on June 25. The Fragment reads one payload containing the operation ID. The ViewModel owns the text input and Confirm action. Trace `isCallValid` and `setCall` in the interactor, then the local-call repository's mapping to Room. Use this screen for a small form, its named actions, and the split between field state, validation and storage. Use the operation's explicit wallet when adapting this example to signing. [Fragment](https://github.com/novasamatech/nova-wallet-android/blob/8581bd9a23223c0e851f1f3827f8870a221e7f70/feature-multisig/operations/src/main/java/io/novafoundation/nova/feature_multisig_operations/presentation/enterCall/MultisigOperationEnterCallFragment.kt) · [ViewModel](https://github.com/novasamatech/nova-wallet-android/blob/8581bd9a23223c0e851f1f3827f8870a221e7f70/feature-multisig/operations/src/main/java/io/novafoundation/nova/feature_multisig_operations/presentation/enterCall/MultisigOperationEnterCallViewModel.kt) · [Component](https://github.com/novasamatech/nova-wallet-android/blob/8581bd9a23223c0e851f1f3827f8870a221e7f70/feature-multisig/operations/src/main/java/io/novafoundation/nova/feature_multisig_operations/presentation/enterCall/di/MultisigOperationEnterCallComponent.kt) · [Module](https://github.com/novasamatech/nova-wallet-android/blob/8581bd9a23223c0e851f1f3827f8870a221e7f70/feature-multisig/operations/src/main/java/io/novafoundation/nova/feature_multisig_operations/presentation/enterCall/di/MultisigOperationEnterCallModule.kt) · [Payload](https://github.com/novasamatech/nova-wallet-android/blob/8581bd9a23223c0e851f1f3827f8870a221e7f70/feature-multisig/operations/src/main/java/io/novafoundation/nova/feature_multisig_operations/presentation/enterCall/MultisigOperationEnterCallPayload.kt) · [Interactor](https://github.com/novasamatech/nova-wallet-android/blob/8581bd9a23223c0e851f1f3827f8870a221e7f70/feature-multisig/operations/src/main/java/io/novafoundation/nova/feature_multisig_operations/domain/details/MultisigOperationDetailsInteractor.kt) · [Repository](https://github.com/novasamatech/nova-wallet-android/blob/8581bd9a23223c0e851f1f3827f8870a221e7f70/feature-account-impl/src/main/java/io/novafoundation/nova/feature_account_impl/data/multisig/repository/RealMultisigOperationLocalCallRepository.kt)

**Gifts · confirm creation (November 2025).** Introduced on November 11 in PR #2195. The navigator passes `CreateGiftConfirmPayload` through the Fragment's `createPayload` and the screen component binds it for the ViewModel. Follow `confirmClicked → createAndSaveGift → saveNewGift` for how a confirmation handles fees and validation, how the interactor submits the operation, and where its result is saved. This is the first reference for an operation Review. [Fragment](https://github.com/novasamatech/nova-wallet-android/blob/5f2a5a49ede5438c8e31fe2466071212d384a55b/feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/presentation/confirm/CreateGiftConfirmFragment.kt) · [ViewModel](https://github.com/novasamatech/nova-wallet-android/blob/5f2a5a49ede5438c8e31fe2466071212d384a55b/feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/presentation/confirm/CreateGiftConfirmViewModel.kt) · [Component](https://github.com/novasamatech/nova-wallet-android/blob/5f2a5a49ede5438c8e31fe2466071212d384a55b/feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/presentation/confirm/di/CreateGiftConfirmComponent.kt) · [Module](https://github.com/novasamatech/nova-wallet-android/blob/5f2a5a49ede5438c8e31fe2466071212d384a55b/feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/presentation/confirm/di/CreateGiftConfirmModule.kt) · [Payload](https://github.com/novasamatech/nova-wallet-android/blob/5f2a5a49ede5438c8e31fe2466071212d384a55b/feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/presentation/confirm/CreateGiftConfirmPayload.kt) · [Interactor](https://github.com/novasamatech/nova-wallet-android/blob/5f2a5a49ede5438c8e31fe2466071212d384a55b/feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/domain/CreateGiftInteractor.kt) · [Repository](https://github.com/novasamatech/nova-wallet-android/blob/5f2a5a49ede5438c8e31fe2466071212d384a55b/feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/data/GiftsRepository.kt) · [Navigator](https://github.com/novasamatech/nova-wallet-android/blob/5f2a5a49ede5438c8e31fe2466071212d384a55b/app/src/main/java/io/novafoundation/nova/app/root/navigation/navigators/gift/GiftNavigator.kt)

Use the pinned files for naming, constructor layout, action handlers and layer boundaries. Apply the current [UI and PayloadCreator contract](ui.md#navigation), [data and cancellation rules](data-and-state.md) and [transaction rules](transactions.md) at the point of use.

## Additional references for individual components

These additional examples were approved on 2026-10-28 for the listed aspects. Their links open working-tree files. Inspect the pinned master version with `git show 2cdfbbc2e2d82c6010046b7aabd872112718547a:<path>`.

<!-- reference-revision: 2cdfbbc2e2d82c6010046b7aabd872112718547a -->

## SwapRouteViewModel.kt

<!-- reference-file: feature-swap-impl/src/main/java/io/novafoundation/nova/feature_swap_impl/presentation/route/SwapRouteViewModel.kt -->
[Working-tree file](../../feature-swap-impl/src/main/java/io/novafoundation/nova/feature_swap_impl/presentation/route/SwapRouteViewModel.kt)

Use for: Derived UI flows and small named mapping functions.
Do not copy blindly: Do not copy deprecated fiat formatting or feature state-store navigation; current explicit-payload and FiatFormatter rules win.

## SwapRouteModule.kt

<!-- reference-file: feature-swap-impl/src/main/java/io/novafoundation/nova/feature_swap_impl/presentation/route/di/SwapRouteModule.kt -->
[Working-tree file](../../feature-swap-impl/src/main/java/io/novafoundation/nova/feature_swap_impl/presentation/route/di/SwapRouteModule.kt)

Use for: Screen Dagger wiring: IntoMap binding and concrete ViewModelProvider creator.
Do not copy blindly: Check current constructor/factory inputs; do not treat older syntax as a formatting rule.

## SwapRouteFragment.kt

<!-- reference-file: feature-swap-impl/src/main/java/io/novafoundation/nova/feature_swap_impl/presentation/route/SwapRouteFragment.kt -->
[Working-tree file](../../feature-swap-impl/src/main/java/io/novafoundation/nova/feature_swap_impl/presentation/route/SwapRouteFragment.kt)

Use for: Binding observers and composing existing list adapters.
Do not copy blindly: Do not copy generic onNotLoaded handling as a full error model or the legacy member order.

## SwapMainSettingsFragment.kt

<!-- reference-file: feature-swap-impl/src/main/java/io/novafoundation/nova/feature_swap_impl/presentation/main/SwapMainSettingsFragment.kt -->
[Working-tree file](../../feature-swap-impl/src/main/java/io/novafoundation/nova/feature_swap_impl/presentation/main/SwapMainSettingsFragment.kt)

Use for: Standard fee, amount and validation UI bindings. Use the current PayloadCreator contract for screen arguments.
Do not copy blindly: Do not copy duplicate setup calls or use the screen as a complete state-management template.

## GiftsRepository.kt

<!-- reference-file: feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/data/GiftsRepository.kt -->
[Working-tree file](../../feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/data/GiftsRepository.kt)

Use for: Repository owns persistence and local/domain mapping.
Do not copy blindly: The reverse status mapper is named toDomain despite returning local data; use accurate mapping names.

## GiftsInteractor.kt

<!-- reference-file: feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/domain/GiftsInteractor.kt -->
[Working-tree file](../../feature-gift-impl/src/main/java/io/novafoundation/nova/feature_gift_impl/domain/GiftsInteractor.kt)

Use for: Interactor orchestrates repositories and wallet-context work.
Do not copy blindly: Wallet selection is captured; this is not a reference for wallet-switch-safe reactive subscriptions.

## NovaSwapCommissionTest.kt

<!-- reference-file: feature-swap-impl/src/test/java/io/novafoundation/nova/feature_swap_impl/domain/model/NovaSwapCommissionTest.kt -->
[Working-tree file](../../feature-swap-impl/src/test/java/io/novafoundation/nova/feature_swap_impl/domain/model/NovaSwapCommissionTest.kt)

Use for: Small deterministic arithmetic and protected-output invariant tests.
Do not copy blindly: Do not generalize a configured rate to other chains or take test success as on-chain proof.

## Selecting another reference

Find a mature analogous flow in master; inspect the collaborator/component contract too.
Record the exact aspect being reused and any conflict with current rules. A random nearby file or a
large class is not an architectural standard merely because it already exists.
Ordinary reuse of these approved aspects does not need another approval. Adding or widening baseline
examples requires review and user approval; whole-file copying remains explicitly excluded.
