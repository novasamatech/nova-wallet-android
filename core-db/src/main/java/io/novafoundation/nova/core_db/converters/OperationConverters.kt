package io.novafoundation.nova.core_db.converters

import androidx.room.TypeConverter
import io.novafoundation.nova.core_db.model.operation.ExtrinsicTypeLocal
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal

class OperationConverters {

    @TypeConverter
    fun fromOperationSource(source: OperationBaseLocal.Source) = source.storedValue

    @TypeConverter
    fun toOperationSource(value: Int) = OperationBaseLocal.Source.entries.first { it.storedValue == value }

    @TypeConverter
    fun fromOperationStatus(status: OperationBaseLocal.Status) = status.storedValue

    @TypeConverter
    fun toOperationStatus(value: Int) = OperationBaseLocal.Status.entries.first { it.storedValue == value }

    @TypeConverter
    fun fromExtrinsicContentType(type: ExtrinsicTypeLocal.ContentType) = type.name

    @TypeConverter
    fun toExtrinsicContentType(name: String): ExtrinsicTypeLocal.ContentType = enumValueOf(name)
}
