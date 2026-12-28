package io.novafoundation.nova.feature_gift_impl.presentation.confirm

import io.novafoundation.nova.common.mixin.api.CustomDialogDisplayer
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_gift_impl.R
import io.novafoundation.nova.feature_gift_impl.presentation.GiftRouter

internal fun pendingFundingDialog(
    resourceManager: ResourceManager,
    router: GiftRouter
): CustomDialogDisplayer.Payload {
    val acknowledge = CustomDialogDisplayer.Payload.DialogAction(
        title = resourceManager.getString(R.string.common_got_it),
        action = router::finishCreateGift
    )

    return CustomDialogDisplayer.Payload(
        title = resourceManager.getString(R.string.gift_transaction_pending_title),
        message = resourceManager.getString(R.string.gift_create_pending_message),
        okAction = acknowledge
    )
}
