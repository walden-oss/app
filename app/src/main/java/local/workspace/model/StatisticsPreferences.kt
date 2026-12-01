package local.workspace.model

import local.workspace.R
import local.workspace.tr
import org.json.JSONObject

internal enum class StatisticsPosition(private val title: Int) {
    TopLeft(R.string.stats_top_left), TopRight(R.string.stats_top_right),
    BottomLeft(R.string.stats_bottom_left), BottomRight(R.string.stats_bottom_right);

    val label get() = tr(title)
}

internal data class StatisticsPreferences(
    val enabled: Boolean = false,
    val position: StatisticsPosition = StatisticsPosition.TopLeft,
    val graph: Boolean = true,
    val details: Boolean = true,
    val opacity: Int = 85,
) {
    fun encodeInto(json: JSONObject): JSONObject = json.put("statisticsOverlay", enabled)
        .put("statisticsPosition", position.name).put("statisticsGraph", graph)
        .put("statisticsDetails", details).put("statisticsOpacity", opacity)

    companion object {
        fun decode(json: JSONObject) = StatisticsPreferences(
            enabled = json.optBoolean("statisticsOverlay"),
            position = StatisticsPosition.entries.firstOrNull { it.name == json.optString("statisticsPosition") }
                ?: StatisticsPosition.TopLeft,
            graph = json.optBoolean("statisticsGraph", true),
            details = json.optBoolean("statisticsDetails", true),
            opacity = json.optInt("statisticsOpacity", 85).coerceIn(30, 100),
        )
    }
}
