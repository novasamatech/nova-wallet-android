package io.novafoundation.nova.feature_swap_impl.presentation.execution

import android.graphics.drawable.Drawable
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletModel
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletUiUseCase
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class SwapExecutionRecipientFormatterTest {

    private val accountRepository = mock(AccountRepository::class.java)

    private val walletUiUseCase = mock(WalletUiUseCase::class.java)

    private val resourceManager = mock(ResourceManager::class.java) { call -> call.arguments.drop(1).joinToString(" · ") }

    private val owner = mock(MetaAccount::class.java)

    private val chain = mock(Chain::class.java)

    private val accountId = ByteArray(32) { it.toByte() }

    private val icon = mock(Drawable::class.java)

    private val wallet = WalletModel(metaId = 7L, name = "Original wallet", icon = icon)

    private val formatter = SwapExecutionRecipientFormatter(
        accountRepository = accountRepository,
        walletUiUseCase = walletUiUseCase,
        resourceManager = resourceManager,
    )

    @Before
    fun setup() = runTest {
        whenever(chain.name).thenReturn("Bittensor")
        whenever(chain.addressPrefix).thenReturn(42)
        whenever(owner.accountIdIn(chain)).thenReturn(accountId)
        whenever(accountRepository.getMetaAccount(7L)).thenReturn(owner)
        whenever(walletUiUseCase.walletUiFor(owner)).thenReturn(wallet)
    }

    @Test
    fun `the saved payout address is decorated with its original owner`() = runTest {
        val address = chain.addressOf(accountId)

        val model = formatter.format(metaAccountId = 7L, address = address, chain = chain)

        assertEquals(address, model.address)
        assertEquals("Original wallet", model.primary)
        assertEquals("${address.take(4)}...${address.takeLast(4)} · Bittensor", model.secondary)
        assertSame(icon, model.icon)
        verify(accountRepository).getMetaAccount(7L)
    }

    @Test
    fun `a different payout address cannot inherit the owner name and icon`() = runTest {
        val address = chain.addressOf(ByteArray(32) { 9 })

        val model = formatter.format(metaAccountId = 7L, address = address, chain = chain)

        assertEquals(address, model.address)
        assertEquals("${address.take(4)}...${address.takeLast(4)}", model.primary)
        assertEquals("Bittensor", model.secondary)
        assertNull(model.icon)
        verifyNoInteractions(walletUiUseCase)
    }

    @Test
    fun `an unavailable network leaves the saved payout address usable`() = runTest {
        val address = "saved-payout-address"

        val model = formatter.format(metaAccountId = 7L, address = address, chain = null)

        assertEquals(address, model.address)
        assertEquals("save...ress", model.primary)
        assertNull(model.secondary)
        assertNull(model.icon)
        verifyNoInteractions(accountRepository, walletUiUseCase)
    }

    @Test
    fun `wallet decoration failure preserves the saved address and network`() = runTest {
        val address = chain.addressOf(accountId)
        whenever(walletUiUseCase.walletUiFor(owner)).thenThrow(IllegalStateException("Unavailable icon"))

        val model = formatter.format(metaAccountId = 7L, address = address, chain = chain)

        assertEquals(address, model.address)
        assertEquals("${address.take(4)}...${address.takeLast(4)}", model.primary)
        assertEquals("Bittensor", model.secondary)
        assertNull(model.icon)
    }

    @Test
    fun `an owner without the receiving account does not decorate the payout`() = runTest {
        val address = chain.addressOf(accountId)
        whenever(owner.accountIdIn(chain)).thenReturn(null)

        val model = formatter.format(metaAccountId = 7L, address = address, chain = chain)

        assertEquals(address, model.address)
        assertNull(model.icon)
        verifyNoInteractions(walletUiUseCase)
    }

    @Test
    fun `malformed payout data cannot be replaced with the wallet address`() = runTest {
        val address = "invalid-address"

        val model = formatter.format(metaAccountId = 7L, address = address, chain = chain)

        assertEquals(address, model.address)
        assertEquals("inva...ress", model.primary)
        assertEquals("Bittensor", model.secondary)
        assertNull(model.icon)
        verifyNoInteractions(walletUiUseCase)
    }

    @Test
    fun `a lowercase Ethereum payout matches the same wallet account`() = runTest {
        val ethereumId = ByteArray(20) { 0xab.toByte() }
        val address = "0x" + "ab".repeat(20)
        whenever(chain.isEthereumBased).thenReturn(true)
        whenever(owner.accountIdIn(chain)).thenReturn(ethereumId)

        val model = formatter.format(metaAccountId = 7L, address = address, chain = chain)

        assertEquals(address, model.address)
        assertEquals("Original wallet", model.primary)
        assertSame(icon, model.icon)
    }

    @Test
    fun `a bad Ethereum checksum does not interrupt tracking or claim a wallet match`() = runTest {
        whenever(chain.isEthereumBased).thenReturn(true)
        whenever(owner.accountIdIn(chain)).thenReturn(ByteArray(20) { 0xab.toByte() })
        val address = "0x" + "AB".repeat(20)

        val model = formatter.format(metaAccountId = 7L, address = address, chain = chain)

        assertEquals(address, model.address)
        assertNull(model.icon)
        verifyNoInteractions(walletUiUseCase)
    }

    @Test
    fun `cancellation during decoration propagates to the caller`() = runTest {
        val cancelled = CancellationException("Cancelled")
        whenever(walletUiUseCase.walletUiFor(owner)).thenThrow(cancelled)

        try {
            formatter.format(metaAccountId = 7L, address = chain.addressOf(accountId), chain = chain)
            fail("Expected cancellation")
        } catch (error: CancellationException) {
            assertSame(cancelled, error)
        }
    }
}
