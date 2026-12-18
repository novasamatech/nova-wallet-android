package io.novafoundation.nova.core_db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val AddExchangerAAssetIds_81_82 = object : Migration(81, 82) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE exchanger_a_orders_new (
                metaId INTEGER NOT NULL,
                orderAttemptId TEXT NOT NULL,
                payChainId TEXT NOT NULL,
                payAssetId INTEGER NOT NULL,
                receiveChainId TEXT NOT NULL,
                receiveAssetId INTEGER NOT NULL,
                exchangerPayAssetId INTEGER NOT NULL,
                exchangerReceiveAssetId INTEGER NOT NULL,
                payAmount TEXT NOT NULL,
                estimatedReceiveAmount TEXT NOT NULL,
                payoutAddress TEXT NOT NULL,
                refundAddress TEXT NOT NULL,
                createdAt INTEGER,
                created_orderId TEXT,
                created_blockReason TEXT,
                created_encryptedOrderKey TEXT,
                created_pollAfterSeconds INTEGER,
                created_depositAddress TEXT,
                created_payAmount TEXT,
                created_receiveAmount TEXT,
                reviewed_specifiedSide TEXT,
                reviewed_requestedAmount TEXT,
                reviewed_amountLimit TEXT,
                reviewed_feeAssetId INTEGER,
                reviewed_feeAmount TEXT,
                reviewed_confirmedAt INTEGER,
                reviewed_signingAddress TEXT,
                submission_state TEXT,
                submission_signingOwner TEXT,
                submission_attempt INTEGER,
                submission_transactionHash TEXT,
                PRIMARY KEY(metaId, orderAttemptId),
                FOREIGN KEY(metaId) REFERENCES meta_accounts(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )

        // Before v82 the wallet IDs were also sent in the order request.
        db.execSQL(
            """
            INSERT INTO exchanger_a_orders_new
            SELECT metaId, orderAttemptId, payChainId, payAssetId, receiveChainId, receiveAssetId,
                   payAssetId, receiveAssetId, payAmount, estimatedReceiveAmount, payoutAddress, refundAddress,
                   createdAt, created_orderId, created_blockReason, created_encryptedOrderKey, created_pollAfterSeconds,
                   created_depositAddress, created_payAmount, created_receiveAmount, reviewed_specifiedSide,
                   reviewed_requestedAmount, reviewed_amountLimit, reviewed_feeAssetId, reviewed_feeAmount,
                   reviewed_confirmedAt, reviewed_signingAddress, submission_state, submission_signingOwner,
                   submission_attempt, submission_transactionHash
            FROM exchanger_a_orders
            """.trimIndent()
        )

        // Dropping the parent can cascade to both tables when foreign keys are enabled.
        val children = listOf("exchanger_a_order_statuses", "swap_exchanger_a_order_links")
        for (table in children) {
            db.execSQL("CREATE TEMP TABLE ${table}_backup AS SELECT * FROM $table")
            db.execSQL("DELETE FROM $table")
        }

        db.execSQL("DROP TABLE exchanger_a_orders")
        db.execSQL("ALTER TABLE exchanger_a_orders_new RENAME TO exchanger_a_orders")
        db.execSQL("CREATE UNIQUE INDEX index_exchanger_a_orders_created_orderId ON exchanger_a_orders(created_orderId)")

        for (table in children) {
            db.execSQL("INSERT INTO $table SELECT * FROM ${table}_backup")
            db.execSQL("DROP TABLE ${table}_backup")
        }
    }
}
