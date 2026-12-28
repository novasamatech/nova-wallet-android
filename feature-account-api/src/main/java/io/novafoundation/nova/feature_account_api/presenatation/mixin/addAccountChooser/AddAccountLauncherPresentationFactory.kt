package io.novafoundation.nova.feature_account_api.presenatation.mixin.addAccountChooser

import kotlinx.coroutines.CoroutineScope

interface AddAccountLauncherPresentationFactory {

    fun create(scope: CoroutineScope, onError: (String) -> Unit): AddAccountLauncherMixin.Presentation
}
