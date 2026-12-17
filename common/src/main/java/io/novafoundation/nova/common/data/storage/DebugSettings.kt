package io.novafoundation.nova.common.data.storage

import kotlinx.coroutines.flow.flowOf
import io.novafoundation.nova.common.BuildConfig
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine

class DebugSettings @Inject constructor(private val preferences: Preferences) {

    fun nodeLogsDisabled(): Boolean = BuildConfig.DEBUG && preferences.getBoolean(NODE_LOGS_KEY, false)

    fun setNodeLogsDisabled(disabled: Boolean) {
        check(BuildConfig.DEBUG)
        preferences.putBoolean(NODE_LOGS_KEY, disabled)
    }

    fun bittensorClaimEnabled(): Boolean = BuildConfig.DEBUG && preferences.getBoolean(CLAIM_KEY, false)

    fun observeBittensorClaim(): Flow<Boolean> = preferences.booleanFlow(CLAIM_KEY, false).map { BuildConfig.DEBUG && it }

    fun setBittensorClaimEnabled(enabled: Boolean) {
        check(BuildConfig.DEBUG)
        if (enabled) preferences.putBoolean(CLAIM_BUTTON_KEY, true)
        preferences.putBoolean(CLAIM_KEY, enabled)
    }

    fun bittensorClaimButtonEnabled(): Boolean =
        BuildConfig.DEBUG && (bittensorClaimEnabled() || preferences.getBoolean(CLAIM_BUTTON_KEY, false))

    fun observeBittensorClaimButton(): Flow<Boolean> = combine(
        observeBittensorClaim(),
        preferences.booleanFlow(CLAIM_BUTTON_KEY, false)
    ) { dryRun, button -> BuildConfig.DEBUG && (dryRun || button) }

    fun setBittensorClaimButtonEnabled(enabled: Boolean) {
        check(BuildConfig.DEBUG)
        if (!enabled) preferences.putBoolean(CLAIM_KEY, false)
        preferences.putBoolean(CLAIM_BUTTON_KEY, enabled)
    }

    fun changeNowSimulation(): ChangeNowSimulation {
        if (!BuildConfig.DEBUG) return ChangeNowSimulation.DISABLED
        return mapChangeNowSimulation(preferences.getString(CHANGE_NOW_SIMULATION_KEY))
    }

    fun observeChangeNowSimulation(): Flow<ChangeNowSimulation> {
        if (!BuildConfig.DEBUG) return flowOf(ChangeNowSimulation.DISABLED)
        return preferences.stringFlow(CHANGE_NOW_SIMULATION_KEY).map(::mapChangeNowSimulation)
    }

    fun setChangeNowSimulation(scenario: ChangeNowSimulation) {
        check(BuildConfig.DEBUG)
        check(scenario in ChangeNowSimulation.selectable)
        preferences.putString(CHANGE_NOW_SIMULATION_KEY, scenario.storageKey)
    }

    private fun mapChangeNowSimulation(value: String?): ChangeNowSimulation {
        return ChangeNowSimulation.selectable.firstOrNull { it.storageKey == value } ?: ChangeNowSimulation.DISABLED
    }

    private companion object {
        const val NODE_LOGS_KEY = "debug.nodeLogs.disabled"
        const val CLAIM_KEY = "debug.bittensor.claim.dryRun"
        const val CLAIM_BUTTON_KEY = "debug.bittensor.claim.alwaysEnabled"
        const val CHANGE_NOW_SIMULATION_KEY = "debug.changeNow.simulation"
    }
}
