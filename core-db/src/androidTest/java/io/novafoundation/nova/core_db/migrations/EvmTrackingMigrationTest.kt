package io.novafoundation.nova.core_db.migrations

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import io.novafoundation.nova.core_db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EvmTrackingMigrationTest {

    @get:Rule
    val migrationHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test
    fun preservesTheNominalAmountOfGiftsWithoutAFundingQuote() {
        val databaseName = "evm-gift-76-77"
        migrationHelper.createDatabase(databaseName, 76).use { db ->
            db.execSQL(
                """
                INSERT INTO meta_accounts(id, name, isSelected, position, type, globallyUniqueId)
                VALUES (1, 'Wallet', 1, 0, 'SECRETS', 'wallet')
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO chains(id, name, icon, prefix, isEthereumBased, isTestNet, hasCrowdloans, swap, customFee, governance, connectionState)
                VALUES ('ethereum', 'Ethereum', '', 1, 1, 0, 0, '[]', '[]', '[]', 'CONNECTED')
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO chain_assets(id, chainId, name, symbol, staking, precision)
                VALUES (0, 'ethereum', 'Ethereum', 'ETH', '[]', 18)
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO gifts(amount, giftAccountId, creatorMetaId, chainId, assetId, status, creationDate)
                VALUES ('10000000000000000000', zeroblob(20), 1, 'ethereum', 0, 'PENDING', 123)
                """.trimIndent()
            )
        }

        migrationHelper.runMigrationsAndValidate(databaseName, 77, true, *AppDatabase.migrations).use { db ->
            db.query("SELECT amount, expectedFundingAmount, status FROM gifts").use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals("10000000000000000000", rows.getString(0))
                assertTrue(rows.isNull(1))
                assertEquals("PENDING", rows.getString(2))
            }
        }
    }

    @Test
    fun preservesPendingHistoryAndCreatesEmptyTrackingTable() {
        val databaseName = "evm-tracking-76-77"
        migrationHelper.createDatabase(databaseName, 76).use { db ->
            db.execSQL(
                """
                INSERT INTO operations(id, address, time, status, source, hash, chainId, assetId)
                VALUES ('transfer', 'sender', 123, 0, 2, '0x1234', 'ethereum', 0)
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO operation_transfers(amount, sender, receiver, fee, operationId, address, chainId, assetId)
                VALUES ('100', 'sender', 'recipient', '3', 'transfer', 'sender', 'ethereum', 0)
                """.trimIndent()
            )
        }

        migrationHelper.runMigrationsAndValidate(databaseName, 77, true, *AppDatabase.migrations).use { db ->
            db.query("SELECT hash, status FROM operations WHERE id = 'transfer'").use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals("0x1234", rows.getString(0))
                assertEquals(0, rows.getInt(1))
            }
            db.query("SELECT amount, receiver, fee FROM operation_transfers WHERE operationId = 'transfer'").use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals("100", rows.getString(0))
                assertEquals("recipient", rows.getString(1))
                assertEquals("3", rows.getString(2))
            }
            db.query("SELECT * FROM evm_transfer_tracking").use { assertEquals(0, it.count) }
            db.execSQL(
                """
                INSERT INTO evm_transfer_tracking(chainId, hash, sender, submittedAt, status)
                VALUES ('ethereum', '0x1234', 'sender', 123, 0)
                """.trimIndent()
            )
            db.query("SELECT recipient, purpose, dropped FROM evm_transfer_tracking").use { rows ->
                assertTrue(rows.moveToFirst())
                assertTrue(rows.isNull(0))
                assertEquals("NORMAL", rows.getString(1))
                assertEquals(0, rows.getInt(2))
            }
        }
    }
}
