package io.novafoundation.nova.feature_account_api.presenatation.mixin.addAccountChooser.ui

import io.novafoundation.nova.common.base.BaseScreenMixin
import io.novafoundation.nova.feature_account_api.presenatation.mixin.addAccountChooser.AddAccountLauncherMixin
import io.novafoundation.nova.feature_account_api.presenatation.mixin.importType.setupImportTypeChooser
import io.novafoundation.nova.feature_cloud_backup_api.presenter.mixin.observeConfirmationAction

fun BaseScreenMixin<*>.setupAddAccountLauncher(mixin: AddAccountLauncherMixin) {
    setupImportTypeChooser(mixin.importTypeChooserMixin)
    observeConfirmationAction(mixin.cloudBackupChangingWarningMixin)

    mixin.showAddAccountTypeChooser.observeEvent {
        AddAccountChooserBottomSheet(
            context = providedContext,
            payload = it
        ).show()
    }
}
