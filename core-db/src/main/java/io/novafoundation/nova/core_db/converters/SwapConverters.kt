package io.novafoundation.nova.core_db.converters

import androidx.room.ProvidedTypeConverter
import androidx.room.TypeConverter
import com.google.gson.Gson
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import javax.inject.Inject

@ProvidedTypeConverter
class SwapConverters @Inject constructor(private val gson: Gson) {

    @TypeConverter
    fun fromRoute(route: List<SwapRouteEdgeLocal>): String = gson.toJson(route)

    @TypeConverter
    fun toRoute(json: String): List<SwapRouteEdgeLocal> = gson.fromJson(json, Array<SwapRouteEdgeLocal>::class.java).toList()

    @TypeConverter
    fun fromFees(fees: List<SwapFeeLocal>): String = gson.toJson(fees)

    @TypeConverter
    fun toFees(json: String): List<SwapFeeLocal> = gson.fromJson(json, Array<SwapFeeLocal>::class.java).toList()
}
