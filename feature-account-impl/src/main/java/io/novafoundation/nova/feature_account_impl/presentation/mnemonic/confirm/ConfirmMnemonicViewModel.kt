package io.novafoundation.nova.feature_account_impl.presentation.mnemonic.confirm

import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.WalletCreationMethod
import io.novafoundation.nova.analytics.WalletCreationStep
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.presentation.DescriptiveButtonState
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.added
import io.novafoundation.nova.common.utils.modified
import io.novafoundation.nova.common.utils.removed
import io.novafoundation.nova.common.vibration.DeviceVibrator
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountInteractor
import io.novafoundation.nova.feature_account_api.presenatation.account.add.AddAccountPayload
import io.novafoundation.nova.feature_account_api.presenatation.account.common.model.toAdvancedEncryption
import io.novafoundation.nova.feature_account_impl.R
import io.novafoundation.nova.feature_account_impl.data.mappers.mapAddAccountPayloadToAddAccountType
import io.novafoundation.nova.feature_account_impl.data.mappers.mapOptionalNameToNameChooserState
import io.novafoundation.nova.feature_account_impl.domain.account.add.AddAccountInteractor
import io.novafoundation.nova.feature_account_impl.presentation.AccountRouter
import io.novasama.substrate_sdk_android.encrypt.junction.BIP32JunctionDecoder
import io.novasama.substrate_sdk_android.encrypt.junction.JunctionDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ConfirmMnemonicViewModel(
    private val interactor: AccountInteractor,
    private val addAccountInteractor: AddAccountInteractor,
    private val router: AccountRouter,
    private val deviceVibrator: DeviceVibrator,
    private val resourceManager: ResourceManager,
    private val config: ConfirmMnemonicConfig,
    private val payload: ConfirmMnemonicPayload,
    private val analyticsService: AnalyticsService
) : BaseViewModel() {

    private val originMnemonic = payload.mnemonic

    private val shuffledMnemonic = originMnemonic.shuffled()

    private val _sourceWords = MutableStateFlow(initialSourceWords())
    val sourceWords: Flow<List<MnemonicWord>> = _sourceWords

    private val _destinationWords = MutableStateFlow<List<MnemonicWord>>(emptyList())
    val destinationWords: Flow<List<MnemonicWord>> = _destinationWords

    val nextButtonState = destinationWords.map {
        if (originMnemonic.size == it.size) {
            DescriptiveButtonState.Enabled(resourceManager.getString(R.string.common_continue))
        } else {
            DescriptiveButtonState.Disabled(resourceManager.getString(R.string.confirm_mnemonic_disabled_button_state))
        }
    }

    val skipVisible = payload.createExtras != null && config.allowShowingSkip

    /**
     * Set once the user navigates to the next step of the flow so that leaving the screen afterwards is not reported as abandoning
     */
    private var proceededToNextStep = false

    fun homeButtonClicked() {
        router.back()
    }

    fun sourceWordClicked(sourceWord: MnemonicWord) {
        val markedAsRemoved = sourceWord.copy(removed = true)

        val destinationWordsSnapshot = _destinationWords.value
        val destinationWord = sourceWord.copy(
            indexDisplay = (destinationWordsSnapshot.size + 1).toString()
        )

        _sourceWords.value = _sourceWords.value.modified(markedAsRemoved, markedAsRemoved.byMyId())
        _destinationWords.value = destinationWordsSnapshot.added(destinationWord)
    }

    fun destinationWordClicked(destinationWord: MnemonicWord) = launch(Dispatchers.Default) {
        val sourceWord = _sourceWords.value.first { it.content == destinationWord.content }
        val modifiedSourceWord = sourceWord.copy(removed = false)

        _sourceWords.value = _sourceWords.value.modified(modifiedSourceWord, modifiedSourceWord.byMyId())
        _destinationWords.value = _destinationWords.value.removed(destinationWord.byMyId()).fixIndices()
    }

    fun reset() {
        _destinationWords.value = emptyList()
        _sourceWords.value = initialSourceWords()
    }

    fun skipClicked() {
        proceed()
    }

    fun continueClicked() {
        val mnemonicFromDestination = _destinationWords.value.map(MnemonicWord::content)

        if (mnemonicFromDestination == originMnemonic) {
            proceed()
        } else {
            deviceVibrator.makeShortVibration()
            showError(
                resourceManager.getString(R.string.common_error_general_title),
                resourceManager.getString(R.string.confirm_mnemonic_not_matching_error_message)
            )
        }
    }

    private fun List<MnemonicWord>.fixIndices(): List<MnemonicWord> {
        return mapIndexed { index, word ->
            word.copy(indexDisplay = (index + 1).toString())
        }
    }

    private fun initialSourceWords(): List<MnemonicWord> {
        return shuffledMnemonic.mapIndexed { index, word ->
            MnemonicWord(
                id = index,
                content = word,
                indexDisplay = null, // source does not have indexing
                removed = false
            )
        }
    }

    private fun proceed() {
        val createExtras = payload.createExtras

        if (createExtras != null) {
            createAccount(createExtras)
        } else {
            finishConfirmGame()
        }
    }

    private fun finishConfirmGame() {
        router.back()
    }

    private fun MnemonicWord.byMyId(): (MnemonicWord) -> Boolean = { it.id == id }

    private fun createAccount(extras: ConfirmMnemonicPayload.CreateExtras) {
        viewModelScope.launch {
            val mnemonicString = originMnemonic.joinToString(" ")

            with(extras) {
                val accountNameState = mapOptionalNameToNameChooserState(accountName)
                val addAccountType = mapAddAccountPayloadToAddAccountType(addAccountPayload, accountNameState)
                val advancedEncryption = advancedEncryptionModel.toAdvancedEncryption()

                addAccountInteractor.createAccount(mnemonicString, advancedEncryption, addAccountType)
                    .onSuccess {
                        proceededToNextStep = true

                        trackWalletCreationCompleted(extras)

                        continueBasedOnCodeStatus()
                    }
                    .onFailure(::showAccountCreationError)
            }
        }
    }

    private fun showAccountCreationError(throwable: Throwable) {
        val (title, message) = when (throwable) {
            is JunctionDecoder.DecodingError, is BIP32JunctionDecoder.DecodingError -> {
                resourceManager.getString(R.string.account_invalid_derivation_path_title) to
                    resourceManager.getString(R.string.account_invalid_derivation_path_message_v2_2_0)
            }

            else -> {
                resourceManager.getString(R.string.common_error_general_title) to
                    resourceManager.getString(R.string.common_undefined_error_message)
            }
        }

        showError(title, message)
    }

    private suspend fun continueBasedOnCodeStatus() {
        val account = payload.createExtras?.addAccountPayload
        when {
            !interactor.isCodeSet() -> router.openCreatePincode()
            account is AddAccountPayload.ChainAccount && account.returnToCaller -> router.finishChainAccountAddition()
            else -> router.openMain()
        }
    }

    override fun onCleared() {
        trackWalletCreationAbandonedIfNeeded()

        super.onCleared()
    }

    private fun trackWalletCreationAbandonedIfNeeded() {
        if (proceededToNextStep) return

        val createExtras = payload.createExtras ?: return
        if (createExtras.addAccountPayload !is AddAccountPayload.MetaAccount) return

        analyticsService.track(AnalyticsEvent.WalletCreationAbandoned(WalletCreationStep.CONFIRM_MNEMONIC))
    }

    private fun trackWalletCreationCompleted(extras: ConfirmMnemonicPayload.CreateExtras) {
        if (extras.addAccountPayload is AddAccountPayload.MetaAccount) {
            analyticsService.track(AnalyticsEvent.WalletCreationCompleted(WalletCreationMethod.CREATE))
        }
    }
}
