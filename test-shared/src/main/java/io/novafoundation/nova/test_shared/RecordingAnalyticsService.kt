package io.novafoundation.nova.test_shared

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsFlushReason
import io.novafoundation.nova.analytics.AnalyticsService

/** Keeps every tracked event in order, so a test can compare the wire names and properties that would be sent. */
class RecordingAnalyticsService : AnalyticsService {

    override var isEnabled = true

    val events = mutableListOf<AnalyticsEvent>()

    /** The part of each event that reaches the backend. */
    val sentEvents: List<SentEvent>
        get() = events.map { SentEvent(it.name, it.properties) }

    override fun track(event: AnalyticsEvent) {
        events += event
    }

    override suspend fun flush(reason: AnalyticsFlushReason) = Unit
}

data class SentEvent(val name: String, val properties: Map<String, Any>)
