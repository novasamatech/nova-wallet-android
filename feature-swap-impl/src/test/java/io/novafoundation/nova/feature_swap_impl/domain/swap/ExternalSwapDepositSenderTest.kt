package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.feature_wallet_api.domain.EvmSubmissionCallbacks
import io.novafoundation.nova.common.utils.Precision
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.signer.NovaSigner
import io.novafoundation.nova.feature_account_api.data.signer.SignerProvider
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.SendUseCase
import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.feature_wallet_api.domain.TransferSubmissionMode
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import java.math.BigInteger

class ExternalSwapDepositSenderTest {

    private val signerProvider = mock(SignerProvider::class.java)
    private val signer = mock(NovaSigner::class.java)
    private val wallet = mock(MetaAccount::class.java)
    private val chain = mock(Chain::class.java)
    private val pay = mock(Chain.Asset::class.java)
    private val feeAsset = mock(Chain.Asset::class.java)
    private val account = ByteArray(32) { 1 }
    private val origin = SubmissionOrigin.singleOrigin(account)

    private val receipt = ExtrinsicSubmission.Substrate(
        hash = "0xf0",
        submissionOrigin = origin,
        callExecutionType = CallExecutionType.IMMEDIATE,
        submissionHierarchy = SubmissionHierarchy(metaAccount = wallet, callExecutionType = CallExecutionType.IMMEDIATE),
    )

    private val sendUseCase = RecordingSendUseCase(receipt)
    private val depositValidation = mock(EvmDepositValidation::class.java)

    private val sender = ExternalSwapDepositSender(
        sendUseCase = sendUseCase,
        signerProvider = signerProvider,
        depositValidation = depositValidation,
    )
    private val amount = BigInteger.valueOf(123456789L)
    private val fee = SubstrateFee(BigInteger.ONE, origin, feeAsset)

    @Test
    fun `submits exact principal using reviewed wallet address and separate fee asset`() = runTest {
        val recipient = setUpAccounts()
        var persistedHash: String? = null

        val hash = submit(recipient) { persistedHash = it }

        val sent = sendUseCase.transfer
        assertSame(wallet, sent.sender)
        assertSame(pay, sent.originChainAsset)
        assertSame(pay, sent.destinationChainAsset)
        assertSame(chain, sent.originChain)
        assertSame(chain, sent.destinationChain)
        assertEquals(recipient, sent.recipient)
        assertEquals(amount, sent.amountPlanks)
        assertFalse(sent.transferringMaxAmount)
        assertSame(feeAsset, (sent.feePaymentCurrency as FeePaymentCurrency.Asset).asset)
        assertEquals(receipt.hash, persistedHash)
        assertEquals(receipt.hash, hash)
    }

    @Test
    fun `signer changes before broadcast never journal or hand off the transfer`() = runTest {
        val recipient = setUpAccounts()
        val differentOrigin = SubmissionOrigin.singleOrigin(ByteArray(32) { 2 })
        for (submission in listOf(
            ExtrinsicSubmission.Substrate(
                hash = receipt.hash,
                submissionOrigin = differentOrigin,
                callExecutionType = CallExecutionType.IMMEDIATE,
                submissionHierarchy = receipt.submissionHierarchy,
            ),
            ExtrinsicSubmission.Substrate(
                hash = receipt.hash,
                submissionOrigin = origin,
                callExecutionType = CallExecutionType.DELAYED,
                submissionHierarchy = SubmissionHierarchy(metaAccount = wallet, callExecutionType = CallExecutionType.DELAYED),
            ),
        )) {
            sendUseCase.submission = submission
            var journaled = false

            val result = runCatching { submit(recipient) { journaled = true } }

            assertTrue(result.isFailure)
            assertFalse(journaled)
            assertFalse(sendUseCase.broadcast)
        }
    }

    @Test
    fun `EVM rejection refers to the exact deposit journaled before broadcast and validation failures never sign`() = runTest {
        setUpAccounts()
        val signerId = ByteArray(20) { 1 }
        val senderOrigin = SubmissionOrigin.singleOrigin(signerId)
        `when`(chain.isEthereumBased).thenReturn(true)
        `when`(pay.type).thenReturn(Chain.Asset.Type.EvmNative)
        `when`(wallet.accountIdIn(chain)).thenReturn(signerId)
        val recipient = chain.addressOf(ByteArray(20) { 2 })
        val reviewed = EvmFee(
            gasLimit = 21_000.toBigInteger(),
            gasPricing = GasPricing.Legacy(BigInteger.TEN),
            submissionOrigin = senderOrigin,
            asset = pay,
        )
        val signed = ExtrinsicSubmission.Evm(receipt.hash, senderOrigin, receipt.submissionHierarchy, BigInteger.ONE)
        sendUseCase.submission = signed
        val recorded = mutableListOf<String>()
        val rejected = mutableListOf<String>()
        suspend fun send() = sender.submit(
            wallet = wallet,
            chain = chain,
            asset = pay,
            depositAddress = recipient,
            amount = amount,
            fee = reviewed,
            onDepositRejected = { rejected += it },
            beforeBroadcast = {
                assertFalse(sendUseCase.broadcast)
                recorded += it
            },
        )

        `when`(depositValidation.canSubmit(any(), any())).thenReturn(false, true)
        assertTrue(runCatching { send() }.isFailure)
        assertFalse(sendUseCase.broadcast)
        assertTrue(recorded.isEmpty())

        assertEquals(signed.hash, send())
        assertEquals(recipient, sendUseCase.transfer.recipient)
        assertEquals(amount, sendUseCase.transfer.amountPlanks)
        assertEquals(listOf(signed.hash), recorded)
        sendUseCase.evmCallbacks.onRejected(signed)
        assertEquals(recorded, rejected)
    }

    private suspend fun submit(recipient: String, record: suspend (String) -> Unit) = sender.submit(
        wallet = wallet,
        chain = chain,
        asset = pay,
        depositAddress = recipient,
        amount = amount,
        fee = fee,
        onDepositRejected = { error("Unexpected rejection") },
        beforeBroadcast = record,
    )

    private suspend fun setUpAccounts(): String {
        `when`(chain.id).thenReturn("hub")
        `when`(chain.addressPrefix).thenReturn(0)
        `when`(pay.chainId).thenReturn("hub")
        `when`(pay.precision).thenReturn(Precision(6))
        `when`(feeAsset.chainId).thenReturn("hub")
        `when`(feeAsset.id).thenReturn(2)
        `when`(wallet.accountIdIn(chain)).thenReturn(account)
        `when`(signerProvider.rootSignerFor(wallet)).thenReturn(signer)
        `when`(signer.callExecutionType()).thenReturn(CallExecutionType.IMMEDIATE)
        return chain.addressOf(ByteArray(32) { 3 })
    }

    private class RecordingSendUseCase(var submission: ExtrinsicSubmission) : SendUseCase {
        lateinit var transfer: WeightedAssetTransfer
        lateinit var evmCallbacks: EvmSubmissionCallbacks
        var broadcast = false

        override suspend fun performOnChainTransfer(
            transfer: WeightedAssetTransfer,
            fee: SubmissionFee,
            coroutineScope: CoroutineScope,
            submissionMode: TransferSubmissionMode,
        ): Result<ExtrinsicSubmission> {
            this.transfer = transfer
            require(submissionMode is TransferSubmissionMode.RecordedBeforeBroadcast)
            if (submission is ExtrinsicSubmission.Evm) evmCallbacks = submissionMode.callbacks as EvmSubmissionCallbacks
            submissionMode.callbacks.onBeforeBroadcast(submission)
            broadcast = true
            return Result.success(submission)
        }

        override suspend fun performOnChainTransferAndAwaitExecution(
            transfer: WeightedAssetTransfer,
            fee: SubmissionFee,
            coroutineScope: CoroutineScope,
            purpose: TransferPurpose,
        ) = error("Unexpected transfer")

        override suspend fun awaitEvmSubmission(chain: Chain, hash: String) = error("Unexpected EVM submission")
    }
}
