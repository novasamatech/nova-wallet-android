package io.novafoundation.nova.runtime.ethereum.transaction

import io.novafoundation.nova.common.utils.ethereumAddressToAccountId
import io.novafoundation.nova.runtime.ethereum.contract.erc20.Erc20Standard
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.ethereum.transaction.builder.RealEvmTransactionBuilder
import io.novasama.substrate_sdk_android.encrypt.MultiChainEncryption
import io.novasama.substrate_sdk_android.encrypt.SignatureWrapper
import io.novasama.substrate_sdk_android.encrypt.keypair.BaseKeypair
import io.novasama.substrate_sdk_android.extensions.fromHex
import io.novasama.substrate_sdk_android.extensions.toHexString
import io.novasama.substrate_sdk_android.runtime.extrinsic.signer.KeyPairSigner
import io.novasama.substrate_sdk_android.runtime.extrinsic.signer.SignedRaw
import io.novasama.substrate_sdk_android.runtime.extrinsic.signer.Signer
import io.novasama.substrate_sdk_android.runtime.extrinsic.signer.SignerPayloadRaw
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.web3j.crypto.Hash
import java.math.BigInteger

// Same public Trust Wallet Core vectors used in the iOS implementation.
class EvmRawTransactionTest {

    private val pricing = GasPricing.Eip1559(2_000_000_000.toBigInteger(), 3_000_000_000.toBigInteger(), 2_500_000_000.toBigInteger())

    private val sender = ByteArray(20)

    @Test
    fun `signs type 2 native transfer`() = runBlocking {
        val builder = RealEvmTransactionBuilder()
        builder.nativeTransfer(543_210_987_654_321.toBigInteger(), "0xB9F5771C27664bF2282D98E09D7F50cEc7cB01a7".ethereumAddressToAccountId())

        val transaction = builder.buildForSign(3L, 6.toBigInteger(), pricing, 21_100.toBigInteger())
        val keypair = BaseKeypair("4f96ed80e9a7555a6f74b3d658afdd9c756b0a40d4ca30c42c2039eb449bb904".fromHex(), ByteArray(0))
        val signer = KeyPairSigner(keypair, MultiChainEncryption.Ethereum)

        val signed = transaction.signEvmTransaction(signer, sender, chainId = 3L)

        assertEquals(
            "0x02f8710306847735940084b2d05e0082526c94b9f5771c27664bf2282d98e09d7f50cec7cb01a78701ee0c29f50cb180c0" +
                "80a092c336138f7d0231fe9422bb30ee9ef10bf222761fe9e04442e3a11e88880c64a06487026011dae03dc281bc21c7d7ed" +
                "e5c2226d197befb813a4ecad686b559e58",
            signed
        )
    }

    @Test
    fun `signs type 2 ERC20 transfer with call data`() = runBlocking {
        val builder = RealEvmTransactionBuilder()
        val erc20 = Erc20Standard()
        val recipient = "0x5322b34c88ed0691971bf52a7047448f0f4efc84".ethereumAddressToAccountId()
        erc20.transact("0x6b175474e89094c44da98b954eedeac495271d0f", builder).transfer(recipient, 2_000_000_000_000_000_000.toBigInteger())

        val transaction = builder.buildForSign(1L, BigInteger.ZERO, pricing, 78_009.toBigInteger())
        val keypair = BaseKeypair("608dcb1742bb3fb7aec002074e3420e4fab7d00cced79ccdac53ed5b27138151".fromHex(), ByteArray(0))
        val signer = KeyPairSigner(keypair, MultiChainEncryption.Ethereum)

        val signed = transaction.signEvmTransaction(signer, sender, chainId = 1L)

        assertEquals(
            "0x02f8b00180847735940084b2d05e00830130b9946b175474e89094c44da98b954eedeac495271d0f80b844a9059cbb0000" +
                "000000000000000000005322b34c88ed0691971bf52a7047448f0f4efc840000000000000000000000000000000000000000" +
                "000000001bc16d674ec80000c080a0adfcfdf98d4ed35a8967a0c1d78b42adb7c5d831cf5a3272654ec8f8bcd7be2ea01164" +
                "1e065684f6aa476f4fd250aa46cd0b44eccdb0a6e1650d658d1998684cdf",
            signed
        )
    }

    @Test
    fun `keeps legacy EIP155 signing unchanged`() = runBlocking {
        val pricing = GasPricing.Legacy(20_000_000_000.toBigInteger())
        val transaction = pricing.createRawTransaction(
            chainId = 1L,
            nonce = 11.toBigInteger(),
            gasLimit = 21_000.toBigInteger(),
            to = "0x3535353535353535353535353535353535353535",
            value = 1_000_000_000_000_000_000.toBigInteger(),
            data = ""
        )

        val signer = object : Signer {
            override suspend fun signRaw(payload: SignerPayloadRaw): SignedRaw {
                assertEquals("15e180a6274b2f6a572b9b51823fce25ef39576d10188ecdcd7de44526c47217", Hash.sha3(payload.message).toHexString(withPrefix = false))

                val signature = SignatureWrapper.Ecdsa(
                    v = byteArrayOf(27),
                    r = "360a84fb41ad07f07c845fedc34cde728421803ebbaae392fc39c116b29fc07b".fromHex(),
                    s = "53bd9d1376e15a191d844db458893b928f3efbfee90c9febf51ab84c97966779".fromHex()
                )
                return SignedRaw(payload, signature)
            }
        }

        val signed = transaction.signEvmTransaction(signer, sender, chainId = 1L)

        assertEquals(
            "0xf86c0b8504a817c800825208943535353535353535353535353535353535353535880de0b6b3a76400008025a0360a84fb" +
                "41ad07f07c845fedc34cde728421803ebbaae392fc39c116b29fc07ba053bd9d1376e15a191d844db458893b928f3efbfee9" +
                "0c9febf51ab84c97966779",
            signed
        )
    }

    @Test
    fun `rejects a typed transaction for a different chain before signing`() = runBlocking {
        val transaction = pricing.createRawTransaction(1L, BigInteger.ZERO, 21_000.toBigInteger(), null, BigInteger.ZERO, "")
        val signer = object : Signer {
            override suspend fun signRaw(payload: SignerPayloadRaw): SignedRaw = error("The signer must not be called")
        }

        val result = runCatching { transaction.signEvmTransaction(signer, sender, chainId = 2L) }

        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }
}
