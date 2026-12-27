package io.novafoundation.nova.runtime.multiNetwork.runtime.types.custom.call

import io.novasama.substrate_sdk_android.runtime.definitions.registry.TypePresetBuilder
import io.novasama.substrate_sdk_android.runtime.definitions.registry.getOrCreate
import io.novasama.substrate_sdk_android.runtime.definitions.types.Type
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.aliasedAs
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericCall
import io.novasama.substrate_sdk_android.runtime.definitions.v14.typeMapping.SiTypeMapping
import io.novasama.substrate_sdk_android.runtime.metadata.v14.PortableType
import io.novasama.substrate_sdk_android.runtime.metadata.v14.path
import io.novasama.substrate_sdk_android.runtime.metadata.v14.type
import io.novasama.substrate_sdk_android.scale.EncodableStruct

private const val RUNTIME_CALL_TYPE_NAME = "RuntimeCall"

/**
 * Maps every `RuntimeCall` type of the metadata to [GenericCall].
 *
 * The SDK does the same by type name, but names a type after its path only when the path is unique.
 * Runtimes with `CachedCall<RuntimeCall>` describe `RuntimeCall` twice under the same path,
 * so both types are named after their ids and the SDK does not recognize them as calls
 */
// TODO(NW-2628): remove this mapping and its use in RuntimeFactory once the used substrate-sdk-android version
// matches PathMatchTypeMapping by the metadata path for types with duplicated paths
object SiRuntimeCallTypeMapping : SiTypeMapping {

    override fun map(
        originalDefinition: EncodableStruct<PortableType>,
        suggestedTypeName: String,
        typesBuilder: TypePresetBuilder
    ): Type<*>? {
        if (originalDefinition.type.path.lastOrNull() != RUNTIME_CALL_TYPE_NAME) return null

        return typesBuilder.getOrCreate(GenericCall.name).aliasedAs(suggestedTypeName)
    }
}
