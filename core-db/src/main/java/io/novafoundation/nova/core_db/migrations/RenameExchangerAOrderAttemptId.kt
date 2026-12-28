package io.novafoundation.nova.core_db.migrations

import androidx.room.RenameColumn
import androidx.room.migration.AutoMigrationSpec

@RenameColumn(tableName = "exchanger_a_orders", fromColumnName = "reviewId", toColumnName = "orderAttemptId")
class RenameExchangerAOrderAttemptId : AutoMigrationSpec
