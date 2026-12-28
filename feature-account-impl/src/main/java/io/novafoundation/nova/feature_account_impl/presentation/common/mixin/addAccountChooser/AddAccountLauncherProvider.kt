package io.novafoundation.nova.feature_account_impl.presentation.common.mixin.addAccountChooser

import androidx.lifecycle.MutableLiveData
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.Event
import io.novafoundation.nova.common.utils.event
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_account_api.domain.model.AddAccountType
import io.novafoundation.nova.feature_account_api.domain.model.LightMetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.presenatation.account.add.AddAccountPayload
import io.novafoundation.nova.feature_account_api.presenatation.account.add.ImportAccountPayload
import io.novafoundation.nova.feature_account_api.presenatation.account.add.SecretType
import io.novafoundation.nova.feature_account_api.presenatation.account.add.asImportType
import io.novafoundation.nova.feature_account_api.presenatation.mixin.addAccountChooser.AddAccountLauncherMixin
import io.novafoundation.nova.feature_account_api.presenatation.mixin.importType.ImportTypeChooserMixin
import io.novafoundation.nova.feature_account_impl.R
import io.novafoundation.nova.feature_account_impl.domain.account.add.AddAccountInteractor
import io.novafoundation.nova.feature_account_impl.presentation.AccountRouter
import io.novafoundation.nova.feature_cloud_backup_api.domain.CloudBackupService
import io.novafoundation.nova.feature_cloud_backup_api.presenter.mixin.CloudBackupChangingWarningMixinFactory
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AddAccountLauncherProvider(
    private val cloudBackupService: CloudBackupService,
    override val importTypeChooserMixin: ImportTypeChooserMixin.Presentation,
    private val resourceManager: ResourceManager,
    private val router: AccountRouter,
    private val addAccountInteractor: AddAccountInteractor,
    private val scope: CoroutineScope,
    private val onError: (String) -> Unit,
    cloudBackupChangingWarningMixinFactory: CloudBackupChangingWarningMixinFactory
) : AddAccountLauncherMixin.Presentation {

    override val cloudBackupChangingWarningMixin = cloudBackupChangingWarningMixinFactory.create(scope)

    override val showAddAccountTypeChooser = MutableLiveData<Event<AddAccountLauncherMixin.AddAccountTypePayload>>()

    private val _creatingAccount = MutableStateFlow(false)
    override val creatingAccount = _creatingAccount.asStateFlow()

    private fun importTypeSelected(chainAccountPayload: AddAccountPayload.ChainAccount, secretType: SecretType) {
        router.openImportAccountScreen(ImportAccountPayload(secretType.asImportType(), chainAccountPayload))
    }

    override fun initiateLaunch(chain: Chain, metaAccount: MetaAccount, returnToCaller: Boolean) {
        if (creatingAccount.value) return

        when (metaAccount.type) {
            LightMetaAccount.Type.SECRETS -> launchAddFromSecrets(chain, metaAccount, returnToCaller)
            LightMetaAccount.Type.WATCH_ONLY -> launchAddWatchOnly(chain, metaAccount)
            LightMetaAccount.Type.LEDGER_LEGACY -> launchAddLedger(chain, metaAccount)

            LightMetaAccount.Type.PARITY_SIGNER,
            LightMetaAccount.Type.POLKADOT_VAULT,
            LightMetaAccount.Type.LEDGER,
            LightMetaAccount.Type.MULTISIG,
            LightMetaAccount.Type.PROXIED -> Unit
        }
    }

    private fun launchAddLedger(chain: Chain, metaAccount: MetaAccount) {
        val chainAccountPayload = AddAccountPayload.ChainAccount(chain.id, metaAccount.id)

        router.openAddLedgerChainAccountFlow(chainAccountPayload)
    }

    private fun launchAddWatchOnly(chain: Chain, metaAccount: MetaAccount) {
        cloudBackupChangingWarningMixin.launchChangingConfirmationIfNeeded {
            val chainAccountPayload = AddAccountPayload.ChainAccount(chain.id, metaAccount.id)

            router.openChangeWatchAccount(chainAccountPayload)
        }
    }

    private fun launchAddFromSecrets(chain: Chain, metaAccount: MetaAccount, returnToCaller: Boolean) {
        val chainAccountPayload = AddAccountPayload.ChainAccount(chainId = chain.id, metaId = metaAccount.id, returnToCaller = returnToCaller)

        val titleTemplate = when {
            returnToCaller -> R.string.accounts_chain_account_title
            metaAccount.hasAccountIn(chain) -> R.string.accounts_change_chain_account
            else -> R.string.accounts_add_chain_account
        }
        val title = resourceManager.getString(titleTemplate, chain.name)

        showAddAccountTypeChooser.value = AddAccountLauncherMixin.AddAccountTypePayload(
            title = title,
            onCreate = { addAccountSelected(chainAccountPayload) },
            onImport = { importAccountSelected(chainAccountPayload) }
        ).event()
    }

    private fun addAccountSelected(payload: AddAccountPayload.ChainAccount) {
        scope.launch {
            val syncEnabled = runCreationStep { cloudBackupService.session.isSyncWithCloudEnabled() } ?: return@launch
            if (syncEnabled) {
                cloudBackupChangingWarningMixin.launchChangingConfirmationIfNeeded {
                    addAccountWithRecommendedSettings(payload)
                }
            } else {
                router.openMnemonicScreen(accountName = null, payload)
            }
        }
    }

    private fun addAccountWithRecommendedSettings(payload: AddAccountPayload.ChainAccount) {
        scope.launch {
            if (!_creatingAccount.compareAndSet(expect = false, update = true)) return@launch

            try {
                runCreationStep {
                    withContext(Dispatchers.Default) {
                        val account = AddAccountType.ChainAccount(chainId = payload.chainId, metaId = payload.metaId)
                        addAccountInteractor.createMetaAccountWithRecommendedSettings(account).getOrThrow()
                    }
                }
            } finally {
                _creatingAccount.value = false
            }
        }
    }

    private suspend inline fun <T> runCreationStep(block: () -> T): T? {
        return runCatchingCancellable(block)
            .onFailure { onError(resourceManager.getString(R.string.common_retry_message)) }
            .getOrNull()
    }

    private fun importAccountSelected(chainAccountPayload: AddAccountPayload.ChainAccount) {
        val payload = ImportTypeChooserMixin.Payload(
            onChosen = {
                cloudBackupChangingWarningMixin.launchChangingConfirmationIfNeeded {
                    importTypeSelected(chainAccountPayload, it)
                }
            }
        )
        importTypeChooserMixin.showChooser(payload)
    }
}
