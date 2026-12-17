package io.novafoundation.nova.core_db.converters

import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation

class SwapSimulationAdapter : TypeAdapter<ChangeNowSimulation>() {

    override fun write(out: JsonWriter, value: ChangeNowSimulation) {
        out.value(value.storageKey)
    }

    override fun read(input: JsonReader): ChangeNowSimulation = ChangeNowSimulation.fromStorageKey(input.nextString())
}
