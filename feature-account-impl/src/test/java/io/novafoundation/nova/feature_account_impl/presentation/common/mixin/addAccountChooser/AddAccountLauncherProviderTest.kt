package io.novafoundation.nova.feature_account_impl.presentation.common.mixin.addAccountChooser

import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.domain.model.AddAccountType
import io.novafoundation.nova.feature_account_api.domain.model.LightMetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.presenatation.account.add.AddAccountPayload
import io.novafoundation.nova.feature_account_api.presenatation.account.add.ImportType
import io.novafoundation.nova.feature_account_api.presenatation.account.add.SecretType
import io.novafoundation.nova.feature_account_api.presenatation.mixin.addAccountChooser.AddAccountLauncherMixin
import io.novafoundation.nova.feature_account_api.presenatation.mixin.importType.ImportTypeChooserProvider
import io.novafoundation.nova.feature_account_impl.R
import io.novafoundation.nova.feature_account_impl.domain.account.add.AddAccountInteractor
import io.novafoundation.nova.feature_account_impl.presentation.AccountRouter
import io.novafoundation.nova.feature_cloud_backup_api.domain.CloudBackupService
import io.novafoundation.nova.feature_cloud_backup_api.domain.CloudBackupSession
import io.novafoundation.nova.feature_cloud_backup_api.presenter.mixin.CloudBackupChangingWarningMixin
import io.novafoundation.nova.feature_cloud_backup_api.presenter.mixin.CloudBackupChangingWarningMixinFactory
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.argThat
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

@OptIn(ExperimentalCoroutinesApi::class)
class AddAccountLauncherProviderTest {

    private val chain = mock(Chain::class.java)

    private val wallet = mock(MetaAccount::class.java)

    private val cloudBackupService = mock(CloudBackupService::class.java)

    private val session = mock(CloudBackupSession::class.java)

    private val warnings = mock(CloudBackupChangingWarningMixin::class.java)

    private val warningFactory = mock(CloudBackupChangingWarningMixinFactory::class.java)

    private val importChooser = ImportTypeChooserProvider()

    private val resources = mock(ResourceManager::class.java)

    private val router = mock(AccountRouter::class.java)

    private val interactor = mock(AddAccountInteractor::class.java)

    private val errors = mutableListOf<String>()

    private val factory = RealAddAccountLauncherPresentationFactory(
        cloudBackupService = cloudBackupService,
        importTypeChooserMixin = importChooser,
        resourceManager = resources,
        router = router,
        addAccountInteractor = interactor,
        cloudBackupChangingWarningMixinFactory = warningFactory,
    )

    @Before
    fun setUp() {
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        whenever(chain.id).thenReturn("ethereum")
        whenever(chain.name).thenReturn("Ethereum")
        whenever(wallet.id).thenReturn(7L)
        whenever(wallet.type).thenReturn(LightMetaAccount.Type.SECRETS)
        whenever(resources.getString(R.string.accounts_add_chain_account, "Ethereum")).thenReturn("Add Ethereum")
        whenever(resources.getString(R.string.accounts_change_chain_account, "Ethereum")).thenReturn("Change Ethereum")
        whenever(resources.getString(R.string.accounts_chain_account_title, "Ethereum")).thenReturn("Ethereum account")
        whenever(resources.getString(R.string.common_retry_message)).thenReturn("Please try again")
        whenever(cloudBackupService.session).thenReturn(session)
        whenever(warningFactory.create(any())).thenReturn(warnings)
    }

    @After
    fun tearDown() {
        ArchTaskExecutor.getInstance().setDelegate(null)
    }

    @Test
    fun `create keeps wallet details navigation by default and returns to a caller only when requested`() = runTest {
        val launcher = factory.create(this) { error(it) }
        whenever(session.isSyncWithCloudEnabled()).thenReturn(false)
        launcher.initiateLaunch(chain, wallet)
        assertEquals("Add Ethereum", launcher.showAddAccountTypeChooser.value?.peekContent()?.title)
        requireNotNull(launcher.showAddAccountTypeChooser.value).peekContent().onCreate()
        runCurrent()
        verify(router).openMnemonicScreen(eq(null), argThat { it.matchesAccount(returnToCaller = false) })

        whenever(wallet.hasAccountIn(chain)).thenReturn(true)
        launcher.initiateLaunch(chain, wallet)
        assertEquals("Change Ethereum", launcher.showAddAccountTypeChooser.value?.peekContent()?.title)

        launcher.initiateLaunch(chain, wallet, returnToCaller = true)
        assertEquals("Ethereum account", launcher.showAddAccountTypeChooser.value?.peekContent()?.title)
        requireNotNull(launcher.showAddAccountTypeChooser.value).peekContent().onCreate()
        runCurrent()
        verify(router).openMnemonicScreen(eq(null), argThat { it.matchesAccount(returnToCaller = true) })
        verifyNoInteractions(warnings, interactor)
    }

    @Test
    fun `import retains the caller and account while waiting for backup confirmation`() = runTest {
        val launcher = factory.create(this) { error(it) }
        var confirm: (() -> Unit)? = null
        doAnswer {
            confirm = it.getArgument(0)
            Unit
        }.`when`(warnings).launchChangingConfirmationIfNeeded(any())

        launcher.initiateLaunch(chain, wallet, returnToCaller = true)
        requireNotNull(launcher.showAddAccountTypeChooser.value).peekContent().onImport()
        requireNotNull(launcher.importTypeChooserMixin.showChooserEvent.value).peekContent().onChosen(SecretType.SEED)
        verifyNoInteractions(router)
        requireNotNull(confirm).invoke()

        verify(router).openImportAccountScreen(
            argThat { it.importType == ImportType.Seed && it.addAccountPayload.matchesAccount(returnToCaller = true) }
        )
    }

    @Test
    fun `cloud sync creates the chain account once after confirmation`() = runTest {
        // Creation runs on a real background thread, so it has to stay in progress until the repeated confirmation is checked.
        val repeatChecked = CountDownLatch(1)
        whenever(interactor.createMetaAccountWithRecommendedSettings(any())).thenAnswer {
            check(repeatChecked.await(5, TimeUnit.SECONDS)) { "The repeated confirmation was not checked" }
            Result.success(Unit)
        }

        val creation = confirmCloudCreation { launcher, confirm ->
            val chooser = launcher.showAddAccountTypeChooser.value
            confirm()
            yield()
            assertTrue(launcher.creatingAccount.value)
            launcher.initiateLaunch(chain, wallet)
            assertSame(chooser, launcher.showAddAccountTypeChooser.value)
            repeatChecked.countDown()
        }

        assertFalse(creation.isCancelled)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun `a rejected account addition shows only the safe localized error`() = runTest {
        whenever(interactor.createMetaAccountWithRecommendedSettings(any())).thenReturn(Result.failure(IllegalStateException("private details")))

        confirmCloudCreation()

        assertEquals(listOf("Please try again"), errors)
    }

    @Test
    fun `an exception preparing the account shows only the safe localized error`() = runTest {
        whenever(interactor.createMetaAccountWithRecommendedSettings(any())).thenThrow(IllegalStateException("private details"))

        confirmCloudCreation()

        assertEquals(listOf("Please try again"), errors)
    }

    @Test
    fun `cancellation in the account result cancels creation without a user error`() = runTest {
        whenever(interactor.createMetaAccountWithRecommendedSettings(any())).thenReturn(Result.failure(CancellationException()))

        val creation = confirmCloudCreation()

        assertTrue(creation.isCancelled)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun `failure to read cloud settings does not fall back to mnemonic entry`() = runTest {
        whenever(session.isSyncWithCloudEnabled()).thenThrow(IllegalStateException("private details"))
        val launcher = factory.create(this) { errors += it }
        launcher.initiateLaunch(chain, wallet, returnToCaller = true)
        requireNotNull(launcher.showAddAccountTypeChooser.value).peekContent().onCreate()
        runCurrent()

        assertEquals(listOf("Please try again"), errors)
        assertFalse(launcher.creatingAccount.value)
        verifyNoInteractions(router, warnings, interactor)
    }

    @Test
    fun `watch only and legacy ledger keep their existing navigation even when caller requests a return`() = runTest {
        val launcher = factory.create(this) { error(it) }
        doAnswer {
            it.getArgument<() -> Unit>(0).invoke()
        }.`when`(warnings).launchChangingConfirmationIfNeeded(any())

        whenever(wallet.type).thenReturn(LightMetaAccount.Type.WATCH_ONLY)
        launcher.initiateLaunch(chain, wallet, returnToCaller = true)
        verify(router).openChangeWatchAccount(argThat { it.matchesAccount(returnToCaller = false) })

        whenever(wallet.type).thenReturn(LightMetaAccount.Type.LEDGER_LEGACY)
        launcher.initiateLaunch(chain, wallet, returnToCaller = true)
        verify(router).openAddLedgerChainAccountFlow(argThat { it.matchesAccount(returnToCaller = false) })
    }

    private suspend fun confirmCloudCreation(
        whileCreating: suspend (launcher: AddAccountLauncherMixin.Presentation, confirm: () -> Unit) -> Unit = { _, _ -> }
    ): Job = coroutineScope {
        whenever(session.isSyncWithCloudEnabled()).thenReturn(true)
        lateinit var confirm: () -> Unit
        doAnswer {
            confirm = it.getArgument(0)
            Unit
        }.`when`(warnings).launchChangingConfirmationIfNeeded(any())

        lateinit var launcher: AddAccountLauncherMixin.Presentation
        launcher = factory.create(this) {
            assertTrue(launcher.creatingAccount.value)
            errors += it
        }
        launcher.initiateLaunch(chain, wallet, returnToCaller = true)
        requireNotNull(launcher.showAddAccountTypeChooser.value).peekContent().onCreate()
        yield()
        assertFalse(launcher.creatingAccount.value)
        verifyNoInteractions(router, interactor)

        confirm()
        val creation = coroutineContext.job.children.single()
        whileCreating(launcher, confirm)
        creation.join()
        assertFalse(launcher.creatingAccount.value)
        verify(interactor).createMetaAccountWithRecommendedSettings(
            argThat { it is AddAccountType.ChainAccount && it.chainId == "ethereum" && it.metaId == 7L }
        )
        verifyNoInteractions(router)
        creation
    }

    private fun AddAccountPayload.matchesAccount(returnToCaller: Boolean): Boolean {
        return this is AddAccountPayload.ChainAccount && chainId == "ethereum" && metaId == 7L && this.returnToCaller == returnToCaller
    }
}
