package io.novafoundation.nova.core_db.migrations

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import io.novafoundation.nova.core_db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GiftRecipientMigrationTest {

    @get:Rule
    val migrationHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test
    fun keepsPendingAndResolvedWatchesWithUnknownRecipients() {
        val databaseName = "evm-gift-77-78"
        migrationHelper.createDatabase(databaseName, 77).use { database ->
            database.execSQL(
                """
                INSERT INTO evm_transfer_tracking(chainId, hash, sender, nonce, submittedAt, status, fee, blockHash, blockNumber)
                VALUES ('chain', 'a', 'sender', '1', 12, 0, NULL, NULL, NULL),
                       ('chain', 'b', 'sender', '2', 13, 1, '150', 'block', '42')
                """.trimIndent()
            )
        }

        migrationHelper.runMigrationsAndValidate(databaseName, 78, true, *AppDatabase.migrations).use { database ->
            database.query("SELECT hash, status, nonce, blockHash, fee, recipient FROM evm_transfer_tracking ORDER BY hash").use { rows ->
                assertEquals(2, rows.count)
                assertTrue(rows.moveToFirst())
                assertEquals("a", rows.getString(0))
                assertEquals(0, rows.getInt(1))
                assertEquals("1", rows.getString(2))
                assertTrue(rows.isNull(5))

                assertTrue(rows.moveToNext())
                assertEquals("b", rows.getString(0))
                assertEquals(1, rows.getInt(1))
                assertEquals("2", rows.getString(2))
                assertEquals("block", rows.getString(3))
                assertEquals("150", rows.getString(4))
                assertTrue(rows.isNull(5))
            }
        }
    }
}
