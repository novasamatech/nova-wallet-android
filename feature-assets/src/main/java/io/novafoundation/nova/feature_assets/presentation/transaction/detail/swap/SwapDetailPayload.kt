package io.novafoundation.nova.feature_assets.presentation.transaction.detail.swap

import android.os.Parcelable
import io.novafoundation.nova.feature_assets.presentation.model.OperationParcelizeModel
import kotlinx.parcelize.Parcelize

@Parcelize
data class SwapDetailPayload(val operation: OperationParcelizeModel.Swap) : Parcelable
