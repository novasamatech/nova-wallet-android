package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import io.novafoundation.nova.common.databinding.BottomSheetActionBinding
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.view.bottomSheet.BaseBottomSheet
import io.novafoundation.nova.common.view.bottomSheet.action.ActionBottomSheetPayload
import io.novafoundation.nova.common.view.bottomSheet.action.ButtonPreferences
import io.novafoundation.nova.common.view.bottomSheet.action.CheckBoxPreferences
import io.novafoundation.nova.common.view.bottomSheet.action.TextAction
import io.novafoundation.nova.common.view.bottomSheet.action.primary
import io.novafoundation.nova.common.view.bottomSheet.action.setupView
import io.novafoundation.nova.feature_swap_impl.R

class SwapTermsBottomSheet : DialogFragment() {

    companion object {
        private const val TAG = "swap_terms"

        fun show(fragmentManager: FragmentManager) {
            if (fragmentManager.isStateSaved || fragmentManager.findFragmentByTag(TAG) != null) return
            SwapTermsBottomSheet().showNow(fragmentManager, TAG)
        }
    }

    private val review by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(requireParentFragment())[SwapConfirmationViewModel::class.java]
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return SwapTermsDialog(
            context = requireContext(),
            onTermsClicked = { review.termsClicked() },
            onContinue = { review.termsAccepted() }
        )
    }
}

private class SwapTermsDialog(
    context: Context,
    onTermsClicked: () -> Unit,
    onContinue: () -> Unit,
) : BaseBottomSheet<BottomSheetActionBinding>(context) {

    override val binder = BottomSheetActionBinding.inflate(LayoutInflater.from(context))

    init {
        val termsLabel = context.getString(R.string.common_terms_of_service)
        val payload = ActionBottomSheetPayload(
            imageRes = R.drawable.ic_swap,
            title = context.getString(R.string.swap_changenow_terms_title),
            subtitle = context.getString(R.string.swap_changenow_terms_description),
            checkBoxPreferences = CheckBoxPreferences(context.getString(R.string.swap_changenow_terms_agreement, termsLabel)) { checked ->
                binder.actionBottomSheetPositiveBtn.isEnabled = checked
            },
            secondaryTextAction = TextAction(text = termsLabel, onClick = onTermsClicked),
            actionButtonPreferences = ButtonPreferences.primary(context.getString(R.string.common_continue), onContinue)
        )

        binder.setupView(payload, onPositiveButtonClicked = ::dismiss, onNeutralButtonClicked = null)
        binder.actionBottomSheetCheckBox.minHeight = 48.dp(context)
        binder.actionBottomSheetPositiveBtn.isEnabled = false
    }
}
