package io.novafoundation.nova.feature_account_api.presenatation.mixin.importType

import io.novafoundation.nova.common.base.BaseScreenMixin

fun BaseScreenMixin<*>.setupImportTypeChooser(mixin: ImportTypeChooserMixin) {
    mixin.showChooserEvent.observeEvent {
        ImportTypeChooserBottomSheet(
            context = providedContext,
            onChosen = it.onChosen,
            allowedSources = it.allowedTypes
        ).show()
    }
}
