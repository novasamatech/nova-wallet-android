package io.novafoundation.nova.feature_swap_impl.presentation.common.views

import io.novafoundation.nova.common.view.input.DecimalInputFilter
import io.novafoundation.nova.common.view.input.setupDecimalInput
import io.novafoundation.nova.common.view.input.setDecimalInputConstraints
import io.novafoundation.nova.common.view.input.DecimalInputConstraints
import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup
import androidx.core.view.updateLayoutParams
import android.widget.EditText
import android.widget.ImageView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.isVisible
import coil.ImageLoader
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.utils.WithContextExtensions
import io.novafoundation.nova.common.utils.images.Icon
import io.novafoundation.nova.common.utils.images.setIconOrMakeGone
import io.novafoundation.nova.common.utils.keyboard.showSoftKeyboard
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.setImageTint
import io.novafoundation.nova.common.validation.FieldValidationResult
import io.novafoundation.nova.common.validation.getReasonOrNull
import io.novafoundation.nova.common.validation.isErrorWithTag
import io.novafoundation.nova.common.view.shape.getInputBackground
import io.novafoundation.nova.common.view.shape.getInputBackgroundError
import io.novafoundation.nova.feature_account_api.presenatation.chain.setTokenIcon
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.ViewSwapAmountInputBinding
import io.novafoundation.nova.feature_swap_impl.presentation.main.input.SwapAmountInputMixin.SwapInputAssetModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.fieldValidation.DepositLimitFieldValidator
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.AmountInputView

class SwapAmountInputView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr),
    WithContextExtensions by WithContextExtensions(context),
    AmountInputView {

    private val binder = ViewSwapAmountInputBinding.inflate(inflater(), this)

    override val amountInput: EditText
        get() = binder.swapAmountInputField

    private val imageLoader: ImageLoader by lazy(LazyThreadSafetyMode.NONE) {
        FeatureUtils.getCommonApi(context).imageLoader()
    }

    init {
        amountInput.setupDecimalInput()
        binder.swapAmountInputEditor.setOnClickListener { amountInput.showSoftKeyboard() }
        binder.swapAmountInputContainer.background = context.getInputBackground()
        binder.swapAmountInputContainer.setAddStatesFromChildren(true)
    }

    fun setSelectTokenClickListener(listener: OnClickListener) {
        binder.swapAmountInputContainer.setOnClickListener(listener)
    }

    /** Changes future edit limits without rewriting the currently displayed amount. */
    fun setInputConstraints(constraints: DecimalInputConstraints) {
        amountInput.setDecimalInputConstraints(constraints)
    }

    fun setApproximate(approximate: Boolean) {
        if (binder.swapAmountInputApproximation.isVisible == approximate) return
        binder.swapAmountInputApproximation.isVisible = approximate
        amountInput.updateLayoutParams<ViewGroup.LayoutParams> {
            width = if (approximate) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        }
    }

    override fun renderAmount(value: String) {
        // A quote can contain more decimals than the provider accepts in a request.
        val filters = amountInput.filters
        amountInput.filters = filters.filterNot { it is DecimalInputFilter }.toTypedArray()
        try {
            amountInput.setText(value)
        } finally {
            amountInput.filters = filters
        }
    }

    fun setModel(model: SwapInputAssetModel) {
        setAssetIcon(model.assetIcon)
        setTitle(model.title)
        setSubtitle(model.subtitleIcon, model.subtitle)
        binder.swapAmountInputFiat.isVisible = model.showInput
        binder.swapAmountInputEditor.isVisible = model.showInput
    }

    override fun setFiatAmount(fiat: CharSequence?) {
        binder.swapAmountInputFiat.text = fiat
    }

    override fun setError(errorState: FieldValidationResult) {
        binder.swapAmountInputError.text = errorState.getReasonOrNull()
        val hasError = errorState is FieldValidationResult.Error
        setErrorEnabled(
            enabled = hasError,
            highlightInput = hasError && !errorState.isErrorWithTag(DepositLimitFieldValidator.ERROR_TAG),
        )
    }

    private fun setTitle(title: CharSequence) {
        binder.swapAmountInputToken.text = title
    }

    private fun setSubtitle(icon: Icon?, subtitle: CharSequence) {
        binder.swapAmountInputSubtitleImage.setIconOrMakeGone(icon, imageLoader)
        binder.swapAmountInputSubtitle.text = subtitle
    }

    private fun setAssetIcon(icon: SwapInputAssetModel.SwapAssetIcon) {
        return when (icon) {
            is SwapInputAssetModel.SwapAssetIcon.Chosen -> {
                binder.swapAmountInputImage.scaleType = ImageView.ScaleType.FIT_CENTER
                binder.swapAmountInputImage.setImageTint(null)
                binder.swapAmountInputImage.setTokenIcon(icon.assetIcon, imageLoader)
                binder.swapAmountInputImage.setBackgroundResource(R.drawable.bg_token_container)
            }

            SwapInputAssetModel.SwapAssetIcon.NotChosen -> {
                binder.swapAmountInputImage.scaleType = ImageView.ScaleType.CENTER_INSIDE
                binder.swapAmountInputImage.setImageTint(context.getColor(R.color.icon_accent))
                binder.swapAmountInputImage.setImageResource(R.drawable.ic_add)
                binder.swapAmountInputImage.setBackgroundResource(R.drawable.ic_swap_asset_default_background)
            }
        }
    }

    private fun setErrorEnabled(enabled: Boolean, highlightInput: Boolean) {
        binder.swapAmountInputError.isVisible = enabled
        if (highlightInput) {
            amountInput.setTextColor(context.getColor(R.color.text_negative))
            binder.swapAmountInputContainer.background = context.getInputBackgroundError()
        } else {
            amountInput.setTextColor(context.getColor(R.color.text_primary))
            binder.swapAmountInputContainer.background = context.getInputBackground()
        }
    }
}
