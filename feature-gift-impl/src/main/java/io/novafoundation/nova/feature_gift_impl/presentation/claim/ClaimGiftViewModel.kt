package io.novafoundation.nova.feature_gift_impl.presentation.claim

import io.novafoundation.nova.common.validation.ValidationExecutor
import io.novafoundation.nova.common.mixin.api.Validatable
import io.novafoundation.nova.feature_gift_impl.domain.GiftSubmission
import io.novafoundation.nova.feature_gift_impl.presentation.common.showGiftReview
import kotlinx.coroutines.flow.collectLatest
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import io.novafoundation.nova.common.address.AddressIconGenerator
import io.novafoundation.nova.common.address.AddressModel
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.presentation.DescriptiveButtonState
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.Event
import io.novafoundation.nova.common.utils.event
import io.novafoundation.nova.common.utils.launchUnit
import io.novafoundation.nova.common.view.AlertModel
import io.novafoundation.nova.common.view.AlertView
import io.novafoundation.nova.feature_account_api.domain.filter.selectAddress.SelectAccountFilter
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountInteractor
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.isControllableWallet
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletUiUseCase
import io.novafoundation.nova.feature_account_api.presenatation.chain.getAssetIconOrFallback
import io.novafoundation.nova.feature_account_api.presenatation.common.mapMetaAccountTypeToNameRes
import io.novafoundation.nova.feature_account_api.presenatation.mixin.selectSingleWallet.SelectSingleWalletMixin
import io.novafoundation.nova.feature_account_api.view.AccountView
import io.novafoundation.nova.feature_gift_impl.R
import io.novafoundation.nova.feature_gift_impl.domain.PreparedGiftClaim
import io.novafoundation.nova.feature_gift_impl.domain.models.ClaimableGift
import kotlinx.coroutines.CancellationException
import io.novafoundation.nova.feature_gift_impl.domain.ClaimGiftInteractor
import io.novafoundation.nova.feature_gift_impl.presentation.GiftRouter
import io.novafoundation.nova.feature_gift_impl.presentation.common.claim.ClaimGiftMixinFactory
import io.novafoundation.nova.feature_gift_impl.presentation.common.UnpackingGiftAnimationFactory
import io.novafoundation.nova.feature_gift_impl.presentation.common.claim.ClaimGiftException
import io.novafoundation.nova.feature_gift_impl.presentation.share.model.GiftAmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.asset
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ClaimGiftViewModel(
    private val router: GiftRouter,
    private val validationExecutor: ValidationExecutor,
    private val payload: ClaimGiftPayload,
    private val claimGiftInteractor: ClaimGiftInteractor,
    private val chainRegistry: ChainRegistry,
    private val unpackingGiftAnimationFactory: UnpackingGiftAnimationFactory,
    private val assetIconProvider: AssetIconProvider,
    private val tokenFormatter: TokenFormatter,
    private val resourceManager: ResourceManager,
    private val walletUiUseCase: WalletUiUseCase,
    private val claimGiftMixinFactory: ClaimGiftMixinFactory,
    private val accountInteractor: AccountInteractor,
    selectSingleWalletMixin: SelectSingleWalletMixin.Factory,
) : BaseViewModel(), Validatable by validationExecutor {

    private val claimableGift = MutableStateFlow<ClaimableGift?>(null)

    private val giftFlow = claimableGift.filterNotNull()

    private val preparation = MutableStateFlow<Result<PreparedGiftClaim>?>(null)

    private val metaIdToClaimGiftFlow = MutableStateFlow<Long?>(null)

    private val metaAccountToClaimGiftFlow = metaIdToClaimGiftFlow.filterNotNull()
        .map { claimGiftInteractor.getMetaAccount(it) }
        .shareInBackground()

    val selectedWalletModel = combine(
        giftFlow,
        metaAccountToClaimGiftFlow
    ) { gift, metaAccountToClaimGift ->
        val addressModel = walletUiUseCase.walletAddressModelOrNull(
            metaAccountToClaimGift,
            gift.chain,
            AddressIconGenerator.SIZE_MEDIUM
        )

        addressModel.asAccountViewModelOrNoAddress(metaAccountToClaimGift, gift.chain)
    }

    val amountModel = combine(
        giftFlow,
        preparation
    ) { gift, result ->
        val quote = result?.getOrNull() as? PreparedGiftClaim.Quoted ?: return@combine null
        val tokenIcon = assetIconProvider.getAssetIconOrFallback(gift.chainAsset)
        val giftAmount = tokenFormatter.formatToken(quote.amountWithFee.amount, gift.chainAsset.symbol)
        GiftAmountModel(tokenIcon = tokenIcon, amount = giftAmount)
    }

    private val _giftClaimedEvent = MutableLiveData<Event<Unit>>()

    val giftClaimedEvent: LiveData<Event<Unit>> = _giftClaimedEvent

    val giftAnimationRes = giftFlow.map {
        val chainAsset = chainRegistry.asset(it.chain.id, it.chainAsset.id)
        unpackingGiftAnimationFactory.getAnimationForAsset(chainAsset.symbol)
    }.distinctUntilChanged()
        .shareInBackground()

    private val selectWalletPayloadFlow = giftFlow.map {
        SelectSingleWalletMixin.Payload(
            chain = it.chain,
            filter = SelectAccountFilter.ControllableWallets()
        )
    }

    val selectWalletMixin = selectSingleWalletMixin.create(
        coroutineScope = this,
        payloadFlow = selectWalletPayloadFlow,
        onWalletSelect = ::onWalletSelect
    )

    val alertModelFlow = combine(
        giftFlow,
        metaAccountToClaimGiftFlow,
        preparation
    ) { gift, metaAccount, result ->
        val prepared = result?.getOrNull()
        when {
            !metaAccount.type.isControllableWallet() -> {
                val metaAccountTypeName = resourceManager.getString(metaAccount.type.mapMetaAccountTypeToNameRes())
                AlertModel(
                    style = AlertView.Style.fromPreset(AlertView.StylePreset.WARNING),
                    message = resourceManager.getString(
                        R.string.claim_gift_uncontrollable_wallet_title,
                        metaAccountTypeName.lowercase()
                    ),
                    subMessages = listOf(resourceManager.getString(R.string.claim_gift_uncontrollable_wallet_message)),
                    linkAction = AlertModel.ActionModel(
                        text = resourceManager.getString(R.string.common_manage_wallets),
                        listener = ::manageWallets
                    ),
                )
            }

            !metaAccount.hasAccountIn(gift.chain) -> AlertModel(
                style = AlertView.Style.fromPreset(AlertView.StylePreset.WARNING),
                message = resourceManager.getString(R.string.claim_gift_no_account_alert_title, gift.chain.name),
                subMessages = listOf(),
            )

            prepared is PreparedGiftClaim.Pending -> AlertModel(
                style = AlertView.Style.fromPreset(AlertView.StylePreset.WARNING),
                message = resourceManager.getString(R.string.gift_transaction_pending_title),
                subMessages = listOfNotNull(prepared.submission.recipient)
            )

            else -> null
        }
    }

    private val claimGiftMixin = claimGiftMixinFactory.create(this)

    val confirmButtonStateFlow = combine(
        claimGiftMixin.claimingInProgressFlow,
        claimGiftMixin.pendingSubmission,
        preparation,
        metaAccountToClaimGiftFlow
    ) { claimingInProgress, pendingSubmission, result, claimMetaAccount ->
        val prepared = result?.getOrNull()
        val gift = claimableGift.value
        when {
            claimingInProgress || result == null -> DescriptiveButtonState.Loading
            prepared == null || gift == null -> DescriptiveButtonState.Enabled(resourceManager.getString(R.string.common_retry))

            pendingSubmission -> DescriptiveButtonState.Disabled(resourceManager.getString(R.string.transaction_status_pending))

            !claimMetaAccount.type.isControllableWallet() -> DescriptiveButtonState.Gone

            !claimMetaAccount.hasAccountIn(gift.chain) -> {
                DescriptiveButtonState.Disabled(resourceManager.getString(R.string.account_select_wallet))
            }

            prepared is PreparedGiftClaim.Pending -> {
                val text = resourceManager.getString(R.string.common_status)
                if (prepared.matches(gift, claimMetaAccount)) DescriptiveButtonState.Enabled(text) else DescriptiveButtonState.Disabled(text)
            }

            else -> DescriptiveButtonState.Enabled(resourceManager.getString(R.string.claim_gift_button))
        }
    }

    init {
        launch { metaAccountToClaimGiftFlow.collectLatest { loadClaim(it) } }
        launch {
            val metaAccount = claimGiftInteractor.getMetaAccountToClaimGift()
            metaIdToClaimGiftFlow.value = metaAccount.id
        }
    }

    fun back() {
        router.back()
    }

    private suspend fun loadClaim(recipient: MetaAccount) {
        preparation.value = null
        try {
            val gift = claimGiftInteractor.getClaimableGift(payload.secret, payload.chainId, payload.assetId)
            claimableGift.value = gift
            preparation.value = Result.success(claimGiftInteractor.prepareClaim(gift, recipient, coroutineScope))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            preparation.value = Result.failure(failure)
            showError(failure)
        }
    }

    fun claimGift() = launchUnit {
        if (claimGiftMixin.pendingSubmission.value || claimGiftMixin.claimingInProgressFlow.value) return@launchUnit

        val result = preparation.value ?: return@launchUnit
        val metaAccountToClaimGift = metaAccountToClaimGiftFlow.first()
        if (metaAccountToClaimGift.id != metaIdToClaimGiftFlow.value) return@launchUnit
        val prepared = result.getOrNull() ?: return@launchUnit loadClaim(metaAccountToClaimGift)
        val gift = giftFlow.first()

        claimGiftMixin.claimGift(gift = gift, prepared = prepared, giftRecipient = metaAccountToClaimGift)
            .onSuccess {
                when (it) {
                    is GiftSubmission.ReviewRequired -> {
                        validationExecutor.showGiftReview(it, resourceManager)
                        loadClaim(metaAccountToClaimGift)
                    }

                    is GiftSubmission.Completed -> {
                        accountInteractor.selectMetaAccount(metaAccountToClaimGift.id)
                        _giftClaimedEvent.value = Unit.event()
                    }
                }
            }
            .onFailure {
                if (prepared is PreparedGiftClaim.Pending && it is ClaimGiftException.UnknownError) loadClaim(metaAccountToClaimGift)
                when (it as ClaimGiftException) {
                    is ClaimGiftException.GiftAlreadyClaimed -> showError(
                        resourceManager.getString(R.string.claim_gift_already_claimed_title),
                        resourceManager.getString(R.string.claim_gift_already_claimed_message)
                    )

                    is ClaimGiftException.InsufficientFeeBalance -> showError(
                        resourceManager.getString(R.string.error_not_enough_to_pay_fee_title),
                        resourceManager.getString(R.string.common_not_enough_funds_message)
                    )

                    is ClaimGiftException.SubmissionInProgress -> Unit

                    is ClaimGiftException.PendingSubmission -> showError(
                        resourceManager.getString(R.string.gift_transaction_pending_title),
                        resourceManager.getString(R.string.gift_claim_pending_message)
                    )

                    is ClaimGiftException.UnknownError -> showError(
                        resourceManager.getString(R.string.claim_gift_default_error_title),
                        resourceManager.getString(R.string.claim_gift_default_error_message)
                    )
                }
            }
    }

    fun onGiftClaimAnimationFinished() = launchUnit {
        showToast(resourceManager.getString(R.string.claim_gift_success_message))

        router.openMainScreen()
    }

    fun selectWalletToClaim() {
        launch {
            val selectedMetaAccount = metaAccountToClaimGiftFlow.first()
            selectWalletMixin.openSelectWallet(selectedMetaAccount.id)
        }
    }

    private fun onWalletSelect(metaId: Long) {
        if (metaId == metaIdToClaimGiftFlow.value) return
        preparation.value = null
        metaIdToClaimGiftFlow.value = metaId
    }

    private fun manageWallets() = launchUnit {
        router.openManageWallets()
    }

    private fun AddressModel?.asAccountViewModelOrNoAddress(
        metaAccountToClaimGift: MetaAccount,
        chain: Chain
    ): AccountView.Model {
        return this?.let { AccountView.Model.Address(it) }
            ?: AccountView.Model.NoAddress(
                metaAccountToClaimGift.name,
                resourceManager.getString(R.string.account_chain_not_found, chain.name)
            )
    }
}
