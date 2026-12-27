package io.novafoundation.nova.runtime.multiNetwork.runtime

import com.google.gson.Gson
import io.novafoundation.nova.core_db.dao.ChainDao
import io.novafoundation.nova.core_db.model.chain.ChainRuntimeInfoLocal
import io.novafoundation.nova.runtime.multiNetwork.chain.model.TypesUsage
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.runtime.RuntimeSnapshot
import kotlinx.coroutines.runBlocking
import org.mockito.Mockito.mock
import java.util.zip.GZIPInputStream

private const val TEST_CHAIN_ID = "test"

/**
 * Creates runtime with [RuntimeFactory] from the opaque metadata of a live network stored in `resources/metadata`.
 *
 * To add a file, call `state_call` with `Metadata_metadata_at_version` and `0x0f000000` (version 15),
 * convert the hex result to bytes and compress them with gzip
 */
fun createRuntimeFromMetadata(metadataFile: String): RuntimeSnapshot = runBlocking {
    val runtimeFilesCache = mock(RuntimeFilesCache::class.java)
    val chainDao = mock(ChainDao::class.java)
    val runtimeInfo = ChainRuntimeInfoLocal(
        chainId = TEST_CHAIN_ID,
        syncedVersion = 1,
        remoteVersion = 1,
        transactionVersion = 1,
        localMigratorVersion = 1
    )
    val metadata = RawRuntimeMetadata(readMetadata(metadataFile), isOpaque = true)

    whenever(chainDao.runtimeInfo(TEST_CHAIN_ID)).thenReturn(runtimeInfo)
    whenever(runtimeFilesCache.getChainMetadata(TEST_CHAIN_ID)).thenReturn(metadata)

    RuntimeFactory(runtimeFilesCache, chainDao, Gson()).constructRuntime(TEST_CHAIN_ID, TypesUsage.NONE).runtime
}

private fun readMetadata(metadataFile: String): ByteArray {
    val resource = requireNotNull(RuntimeFactory::class.java.getResourceAsStream("/metadata/$metadataFile.scale.gz"))

    return GZIPInputStream(resource).use { it.readBytes() }
}
