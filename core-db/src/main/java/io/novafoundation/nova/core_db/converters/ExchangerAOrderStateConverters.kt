package io.novafoundation.nova.core_db.converters

import androidx.room.TypeConverter
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal.State

class ExchangerAOrderStateConverters {

    @TypeConverter
    fun fromState(state: State): String = state.storageKey

    @TypeConverter
    fun toState(value: String): State = State.entries.firstOrNull { it.storageKey == value } ?: State.UNKNOWN
}
