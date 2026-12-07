package io.novafoundation.nova.common.interfaces

class CompoundAppInitializer(
    private val initializers: Set<AppInitializer>
) : AppInitializer {

    override fun initialize() {
        initializers.forEach { it.initialize() }
    }
}
