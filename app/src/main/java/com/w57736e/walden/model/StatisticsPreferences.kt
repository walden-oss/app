package com.w57736e.walden.model

import com.w57736e.walden.R
import com.w57736e.walden.tr
import org.json.JSONObject

internal enum class StatisticsPosition(private val title: Int) {
    TopLeft(R.string.stats_top_left), TopRight(R.string.stats_top_right),
    BottomLeft(R.string.stats_bottom_left), BottomRight(R.string.stats_bottom_right);

    val label get() = tr(title)
}

internal enum class StatisticsMetric(val storageKey: String, private val title: Int, val detail: Boolean = false) {
    Fps("statisticsFps", R.string.stats_metric_fps),
    Low("statisticsLow", R.string.stats_one_percent_low),
    Graph("statisticsGraph", R.string.stats_history),
    Resolution("statisticsResolution", R.string.stats_metric_resolution, detail = true),
    Refresh("statisticsRefresh", R.string.stats_metric_refresh, detail = true),
    Buffers("statisticsBuffers", R.string.stats_metric_buffers, detail = true),
    Submission("statisticsSubmission", R.string.stats_metric_submit, detail = true),
    Superseded("statisticsSuperseded", R.string.stats_metric_superseded, detail = true);

    val label get() = tr(title)
}

internal data class StatisticsPreferences(
    val enabled: Boolean = false,
    val position: StatisticsPosition = StatisticsPosition.TopLeft,
    val placementOverride: OverlayPlacement? = null,
    val metrics: Set<StatisticsMetric> = StatisticsMetric.entries.toSet(),
    val opacity: Int = 85,
    val blurDp: Int = 0,
) {
    val placement get() = placementOverride ?: position.placement
    val activePreset get() = StatisticsPosition.entries.firstOrNull { it.placement == placement }
    fun selectPreset(preset: StatisticsPosition) = copy(position = preset, placementOverride = null)

    operator fun contains(metric: StatisticsMetric) = metric in metrics

    fun encodeInto(json: JSONObject): JSONObject = json.put("statisticsOverlay", enabled)
        .put("statisticsPosition", position.name).put("statisticsPlacement", placementOverride?.encode()).put("statisticsOpacity", opacity).put("statisticsBlurDp", blurDp)
        .apply { for (metric in StatisticsMetric.entries) put(metric.storageKey, metric in metrics) }

    companion object {
        val Opacity = 25..100
        val Blur = 0..32

        fun migrateDetails(json: JSONObject) {
            if (!json.has("statisticsDetails")) return
            for (metric in StatisticsMetric.entries.filter(StatisticsMetric::detail)) {
                if (!json.has(metric.storageKey)) json.put(metric.storageKey, json.optBoolean("statisticsDetails", true))
            }
            json.remove("statisticsDetails")
        }

        fun decode(json: JSONObject): StatisticsPreferences {
            val metrics = StatisticsMetric.entries.filterTo(mutableSetOf()) {
                json.optBoolean(it.storageKey, !it.detail || json.optBoolean("statisticsDetails", true))
            }
            return StatisticsPreferences(
                enabled = json.optBoolean("statisticsOverlay"),
                position = StatisticsPosition.entries.firstOrNull { it.name == json.optString("statisticsPosition") }
                    ?: StatisticsPosition.TopLeft,
                placementOverride = OverlayPlacement.decode(json.optJSONObject("statisticsPlacement")),
                metrics = metrics.ifEmpty { setOf(StatisticsMetric.Fps) },
                opacity = json.optInt("statisticsOpacity", 85).coerceIn(Opacity),
                blurDp = json.optInt("statisticsBlurDp").coerceIn(Blur),
            )
        }
    }
}
