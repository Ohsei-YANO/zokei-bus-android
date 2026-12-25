package jp.ac.zokei.buswidget.data

import org.json.JSONArray
import org.json.JSONObject

data class RailwayOption(
    val id: String,
    val name: String,
    val shortName: String,
    val colorHex: String
)

object RailwayCatalog {
    val DEFAULT_LINE_IDS: List<String> = listOf("yokohama")

    val ALL_OPTIONS: List<RailwayOption> = listOf(
        RailwayOption("yokohama", "JR 横浜線", "横浜線", "#80C342"),
        RailwayOption("chuo-rapid", "JR 中央線快速", "中央線快速", "#F15A22"),
        RailwayOption("keio-sagamihara", "京王 相模原線", "京王相模原線", "#DD0077"),
        RailwayOption("odakyu-odawara", "小田急 小田原線", "小田急線", "#2288CC"),
        RailwayOption("sagami", "JR 相模線", "相模線", "#009793"),
        RailwayOption("tokyu-denentoshi", "東急 田園都市線", "田園都市線", "#20A288"),
        RailwayOption("keio-line", "京王線・高尾線", "京王線", "#DD0077"),
        RailwayOption("hachiko", "JR 八高線", "八高線", "#A8A39D"),
        RailwayOption("nambu", "JR 南武線", "南武線", "#FFD400"),
        RailwayOption("odakyu-tama", "小田急 多摩線", "小田急多摩線", "#2288CC")
    )
}

data class WidgetSummary(
    val success: Boolean,
    val jst: JstTime,
    val bus: BusInfo,
    val railways: List<RailwayStatus>,
    val railwayAlertCount: Int
)

data class JstTime(
    val date: String,
    val time: String,
    val weekday: String
)

data class BusInfo(
    val scheduleType: String,
    val scheduleLabel: String,
    val isSuspended: Boolean,
    val notice: String?,
    val fromStation: BusDirection,
    val fromUniv: BusDirection
)

data class BusDirection(
    val label: String,
    val isAfterLastBus: Boolean,
    val nextTime: String?,
    val minutesUntilNext: Int?,
    val next: List<BusDeparture>,
    val nextOperatingFirstBus: FirstBus?
)

data class BusDeparture(
    val time: String,
    val minutesUntil: Int
)

data class FirstBus(
    val date: String,
    val time: String
)

data class RailwayStatus(
    val id: String,
    val name: String,
    val shortName: String,
    val color: String,
    val status: String,
    val detail: String,
    val level: String,
    val isNormal: Boolean,
    val sourceUrl: String
)

object WidgetJsonParser {
    fun parse(rawJson: String): WidgetSummary {
        val root = JSONObject(rawJson)
        val success = root.optBoolean("success", false)

        val jstObj = root.optJSONObject("jst") ?: JSONObject()
        val jst = JstTime(
            date = jstObj.optString("date", ""),
            time = jstObj.optString("time", "--:--"),
            weekday = jstObj.optString("weekday", "")
        )

        val busObj = root.optJSONObject("bus") ?: JSONObject()
        val bus = BusInfo(
            scheduleType = busObj.optString("scheduleType", "weekday"),
            scheduleLabel = busObj.optString("scheduleLabel", "時刻表"),
            isSuspended = busObj.optBoolean("isSuspended", false),
            notice = busObj.optStringOrNull("notice"),
            fromStation = parseDirection(
                busObj.optJSONObject("fromStation"),
                defaultLabel = "相原駅 → 大学"
            ),
            fromUniv = parseDirection(
                busObj.optJSONObject("fromUniv"),
                defaultLabel = "大学 → 相原駅"
            )
        )

        val railwaysArray = root.optJSONArray("railways") ?: JSONArray()
        val railways = buildList {
            for (i in 0 until railwaysArray.length()) {
                val item = railwaysArray.optJSONObject(i) ?: continue
                add(
                    RailwayStatus(
                        id = item.optString("id", ""),
                        name = item.optString("name", ""),
                        shortName = item.optString("shortName", item.optString("name", "")),
                        color = item.optString("color", "#0B5D69"),
                        status = item.optString("status", "不明"),
                        detail = item.optString("detail", ""),
                        level = item.optString("level", "info"),
                        isNormal = item.optBoolean("isNormal", true),
                        sourceUrl = item.optString("sourceUrl", "")
                    )
                )
            }
        }

        val alertCount = root.optInt(
            "railwayAlertCount",
            railways.count { !it.isNormal }
        )

        return WidgetSummary(
            success = success,
            jst = jst,
            bus = bus,
            railways = railways,
            railwayAlertCount = alertCount
        )
    }

    private fun parseDirection(obj: JSONObject?, defaultLabel: String): BusDirection {
        if (obj == null) {
            return BusDirection(
                label = defaultLabel,
                isAfterLastBus = false,
                nextTime = null,
                minutesUntilNext = null,
                next = emptyList(),
                nextOperatingFirstBus = null
            )
        }

        val nextArray = obj.optJSONArray("next") ?: JSONArray()
        val nextList = buildList {
            for (i in 0 until nextArray.length()) {
                val dep = nextArray.optJSONObject(i) ?: continue
                val time = dep.optString("time", "")
                if (time.isNotEmpty()) {
                    add(
                        BusDeparture(
                            time = time,
                            minutesUntil = dep.optInt("minutesUntil", 0)
                        )
                    )
                }
            }
        }

        val firstBusObj = obj.optJSONObject("nextOperatingFirstBus")
        val firstBus = if (firstBusObj != null) {
            val d = firstBusObj.optString("date", "")
            val t = firstBusObj.optString("time", "")
            if (d.isNotEmpty() && t.isNotEmpty()) FirstBus(d, t) else null
        } else {
            null
        }

        val minutesUntilNext = if (obj.has("minutesUntilNext") && !obj.isNull("minutesUntilNext")) {
            obj.optInt("minutesUntilNext")
        } else {
            null
        }

        return BusDirection(
            label = obj.optString("label", defaultLabel),
            isAfterLastBus = obj.optBoolean("isAfterLastBus", false),
            nextTime = obj.optStringOrNull("nextTime"),
            minutesUntilNext = minutesUntilNext,
            next = nextList,
            nextOperatingFirstBus = firstBus
        )
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = optString(key, "")
        return value.ifBlank { null }
    }
}
