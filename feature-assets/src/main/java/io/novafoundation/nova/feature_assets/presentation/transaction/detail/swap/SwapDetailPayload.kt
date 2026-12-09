package io.novafoundation.nova.feature_assets.presentation.transaction.detail.swap

import android.os.Parcelable
import io.novafoundation.nova.feature_assets.presentation.model.OperationParcelizeModel
import kotlinx.parcelize.Parcelize

sealed interface SwapDetailPayload : Parcelable {

    @Parcelize
    data class Indexed(val operation: OperationParcelizeModel.Swap) : SwapDetailPayload

    @Parcelize
    data class Saved(val metaAccountId: Long, val operationId: String) : SwapDetailPayload
}
