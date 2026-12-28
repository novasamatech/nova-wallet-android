package io.novafoundation.nova.feature_account_impl.presentation.common.mixin.addAccountChooser

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.presenatation.mixin.addAccountChooser.AddAccountLauncherMixin
import io.novafoundation.nova.feature_account_api.presenatation.mixin.addAccountChooser.AddAccountLauncherPresentationFactory
import io.novafoundation.nova.feature_account_api.presenatation.mixin.importType.ImportTypeChooserMixin
import io.novafoundation.nova.feature_account_impl.domain.account.add.AddAccountInteractor
import io.novafoundation.nova.feature_account_impl.presentation.AccountRouter
import io.novafoundation.nova.feature_cloud_backup_api.domain.CloudBackupService
import io.novafoundation.nova.feature_cloud_backup_api.presenter.mixin.CloudBackupChangingWarningMixinFactory
import kotlinx.coroutines.CoroutineScope

class RealAddAccountLauncherPresentationFactory(
    private val cloudBackupService: CloudBackupService,
    private val importTypeChooserMixin: ImportTypeChooserMixin.Presentation,
    private val resourceManager: ResourceManager,
    private val router: AccountRouter,
    private val addAccountInteractor: AddAccountInteractor,
    private val cloudBackupChangingWarningMixinFactory: CloudBackupChangingWarningMixinFactory
) : AddAccountLauncherPresentationFactory {

    override fun create(scope: CoroutineScope, onError: (String) -> Unit): AddAccountLauncherMixin.Presentation {
        return AddAccountLauncherProvider(
            cloudBackupService = cloudBackupService,
            importTypeChooserMixin = importTypeChooserMixin,
            resourceManager = resourceManager,
            router = router,
            addAccountInteractor = addAccountInteractor,
            scope = scope,
            onError = onError,
            cloudBackupChangingWarningMixinFactory = cloudBackupChangingWarningMixinFactory
        )
    }
}
