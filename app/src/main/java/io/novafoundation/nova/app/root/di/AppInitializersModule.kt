package io.novafoundation.nova.app.root.di

import android.content.Context
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoSet
import io.novafoundation.nova.app.root.presentation.common.FirebaseServiceInitializer
import io.novafoundation.nova.app.root.presentation.common.SwapExecutionLifecycleObserver
import io.novafoundation.nova.analytics.AnalyticsOptOutManager
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.transport.AnalyticsLifecycleInitializer
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.common.utils.coroutines.DangerousScope
import io.novafoundation.nova.common.utils.coroutines.RootScope
import io.novafoundation.nova.common.interfaces.CompoundAppInitializer
import io.novafoundation.nova.common.interfaces.AppInitializer
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapExecutionTracking

@Module
class AppInitializersModule {

    @Provides
    @IntoSet
    fun provideFirebaseServiceInitializer(
        context: Context
    ): AppInitializer {
        return FirebaseServiceInitializer(context)
    }

    @Provides
    @FeatureScope
    @IntoSet
    fun provideSwapExecutionLifecycleObserver(swapExecutionTracking: SwapExecutionTracking): AppInitializer {
        return SwapExecutionLifecycleObserver(swapExecutionTracking, ProcessLifecycleOwner.get().lifecycle)
    }

    @OptIn(DangerousScope::class)
    @Provides
    @IntoSet
    fun provideAnalyticsLifecycleInitializer(
        rootScope: RootScope,
        analyticsService: AnalyticsService,
        optOutManager: AnalyticsOptOutManager
    ): AppInitializer {
        return AnalyticsLifecycleInitializer(rootScope, analyticsService, optOutManager)
    }

    @Provides
    @FeatureScope
    fun provideCompoundAppInitializer(
        initializers: Set<@JvmSuppressWildcards AppInitializer>
    ): AppInitializer {
        return CompoundAppInitializer(initializers)
    }
}
