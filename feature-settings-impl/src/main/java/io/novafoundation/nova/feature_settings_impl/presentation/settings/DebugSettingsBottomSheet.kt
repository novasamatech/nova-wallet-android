package io.novafoundation.nova.feature_settings_impl.presentation.settings

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import androidx.annotation.StringRes
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.view.bottomSheet.BaseBottomSheet
import io.novafoundation.nova.common.view.input.chooser.ListChooserBottomSheet
import io.novafoundation.nova.common.view.input.chooser.ListChooserMixin
import io.novafoundation.nova.feature_settings_impl.R
import io.novafoundation.nova.feature_settings_impl.databinding.BottomSheetDebugSettingsBinding

class DebugSettingsBottomSheet(
    context: Context,
    private val claimEnabled: Boolean,
    private val onClaimChanged: (Boolean) -> Unit,
    private val claimButtonEnabled: Boolean,
    private val onClaimButtonChanged: (Boolean) -> Unit,
    private val nodeLogsDisabled: Boolean,
    private val onNodeLogsChanged: (Boolean) -> Unit,
    changeNowSimulation: ChangeNowSimulation,
    private val onChangeNowSimulationChanged: (ChangeNowSimulation) -> Unit
) : BaseBottomSheet<BottomSheetDebugSettingsBinding>(context) {

    override val binder = BottomSheetDebugSettingsBinding.inflate(LayoutInflater.from(context))

    private val simulationOptions = ChangeNowSimulation.selectable.map { scenario ->
        ListChooserMixin.Model(value = scenario, display = context.getString(scenario.labelRes()))
    }

    private var selectedSimulation = simulationOptions.first { it.value == changeNowSimulation }

    private var simulationChooser: ListChooserBottomSheet<ChangeNowSimulation>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binder.disableNodeLogs.field.isChecked = nodeLogsDisabled
        binder.disableNodeLogs.field.setOnCheckedChangeListener { _, disabled -> onNodeLogsChanged(disabled) }
        binder.claimDebug.field.isChecked = claimEnabled
        binder.claimButtonDebug.field.isChecked = claimButtonEnabled
        binder.claimDebug.field.setOnCheckedChangeListener { _, enabled ->
            onClaimChanged(enabled)
            if (enabled) binder.claimButtonDebug.field.isChecked = true
        }
        binder.claimButtonDebug.field.setOnCheckedChangeListener { _, enabled ->
            onClaimButtonChanged(enabled)
            if (!enabled) binder.claimDebug.field.isChecked = false
        }

        showSelectedSimulation()
        binder.changeNowScenario.setOnClickListener { chooseSimulation() }
    }

    override fun dismiss() {
        simulationChooser?.dismiss()
        simulationChooser = null
        super.dismiss()
    }

    private fun chooseSimulation() {
        if (simulationChooser?.isShowing == true) return

        val payload = ListChooserBottomSheet.Payload(
            data = simulationOptions,
            selected = selectedSimulation,
            titleRes = R.string.debug_changenow_scenario
        )
        simulationChooser = ListChooserBottomSheet(
            context = context,
            payload = payload,
            onClicked = { _, selected ->
                onChangeNowSimulationChanged(selected.value)
                selectedSimulation = selected
                showSelectedSimulation()
            }
        ).also { it.show() }
    }

    private fun showSelectedSimulation() {
        binder.changeNowScenario.setTitle(selectedSimulation.display)
        binder.changeNowScenario.contentDescription = context.getString(R.string.debug_changenow_selected_scenario, selectedSimulation.display)
    }
}

@StringRes
private fun ChangeNowSimulation.labelRes(): Int = when (this) {
    ChangeNowSimulation.DISABLED -> R.string.debug_changenow_disabled
    ChangeNowSimulation.COMPLETED -> R.string.debug_changenow_completed
    ChangeNowSimulation.REFUNDED -> R.string.debug_changenow_refunded
    ChangeNowSimulation.FAILED -> R.string.debug_changenow_failed
    ChangeNowSimulation.ON_HOLD -> R.string.debug_changenow_on_hold
    ChangeNowSimulation.EXPIRED -> R.string.debug_changenow_expired
    ChangeNowSimulation.UNKNOWN -> R.string.debug_changenow_unknown
    ChangeNowSimulation.BELOW_MINIMUM -> R.string.debug_changenow_below_minimum
    ChangeNowSimulation.ABOVE_MAXIMUM -> R.string.debug_changenow_above_maximum
    ChangeNowSimulation.WARNING -> R.string.debug_changenow_warning
    ChangeNowSimulation.QUOTE_WITHOUT_DETAILS -> R.string.debug_changenow_quote_without_details
    ChangeNowSimulation.PAIR_UNAVAILABLE -> R.string.debug_changenow_pair_unavailable
    ChangeNowSimulation.INVALID_ADDRESS -> R.string.debug_changenow_invalid_address
    ChangeNowSimulation.ORDER_NOT_FOUND -> R.string.debug_changenow_order_not_found
    ChangeNowSimulation.RATE_LIMITED -> R.string.debug_changenow_rate_limited
    ChangeNowSimulation.PROVIDER_UNAVAILABLE -> R.string.debug_changenow_provider_unavailable
    ChangeNowSimulation.UPSTREAM_UNAVAILABLE -> R.string.debug_changenow_upstream_unavailable
    ChangeNowSimulation.UPSTREAM_INVALID_RESPONSE -> R.string.debug_changenow_upstream_invalid_response
    ChangeNowSimulation.SLOW -> R.string.debug_changenow_slow
    ChangeNowSimulation.UNSUPPORTED -> R.string.common_unknown
}
