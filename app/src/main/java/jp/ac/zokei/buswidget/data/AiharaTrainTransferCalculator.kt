package jp.ac.zokei.buswidget.data

import android.content.Context
import org.json.JSONObject

enum class TrainTransferDirection(
    val prefValue: String,
    val label: String,
    val shortLabel: String,
    val jsonKey: String?
) {
    HACHIOJI("hachioji", "八王子方面（2番線）", "八王子方面", "toHachioji"),
    YOKOHAMA("yokohama", "町田・横浜方面（1番線）", "横浜方面", "toYokohama"),
    NONE("none", "表示しない", "非表示", null);

    companion object {
        fun fromPref(value: String?): TrainTransferDirection =
            entries.firstOrNull { it.prefValue == value } ?: HACHIOJI
    }
}

data class TrainDepartureEntry(
    val hour: Int,
    val minute: Int,
    val timeStr: String,
    val destination: String,
    val trainType: String
) {
    val totalMinutes: Int
        get() = (if (hour < 4) hour + 24 else hour) * 60 + minute
}

data class TrainConnection(
    val train: TrainDepartureEntry,
    val slackMinutes: Int,
    val isDepartingFromAihara: Boolean,
    val direction: TrainTransferDirection
) {
    fun formatCompactWidgetText(): String {
        return if (isDepartingFromAihara) {
            val dest = train.destination.ifBlank { direction.shortLabel }
            "🚆 ${train.timeStr} $dest・乗換${slackMinutes}分"
        } else {
            "🚆 ${train.timeStr}着(${direction.shortLabel})・乗換${slackMinutes}分"
        }
    }
}

object AiharaTrainTransferCalculator {
    private const val ASSET_FILE = "aihara_train_timetable.json"
    private const val BUS_TRAVEL_MINUTES = 5
    private const val ARRIVAL_LOOKBACK_MINUTES = 35

    @Volatile
    private var cachedTimetable: Map<String, Map<String, List<TrainDepartureEntry>>>? = null

    fun findConnection(
        context: Context,
        summary: WidgetSummary,
        busDirection: BusRouteDirection,
        busTimeStr: String,
        trainDirection: TrainTransferDirection,
        transferMinutes: Int
    ): TrainConnection? {
        val dirKey = trainDirection.jsonKey ?: return null
        val busTotalMin = parseTimeToTotalMinutes(busTimeStr) ?: return null
        val timetable = loadTimetable(context) ?: return null

        val isHoliday = summary.bus.scheduleType == "saturday" ||
            summary.bus.scheduleType == "sunday_holiday" ||
            summary.jst.weekday == "土" ||
            summary.jst.weekday == "日"

        val dayKey = if (isHoliday) "holiday" else "weekday"
        val trains = timetable[dayKey]?.get(dirKey).orEmpty()
        if (trains.isEmpty()) return null

        val buffer = transferMinutes.coerceIn(0, 15)

        return if (busDirection == BusRouteDirection.FROM_UNIV) {
            // Bus departs Univ at busTotalMin -> arrives Aihara at busTotalMin + 5
            val busArrival = busTotalMin + BUS_TRAVEL_MINUTES
            val minTrainMin = busArrival + buffer
            val match = trains.firstOrNull { it.totalMinutes >= minTrainMin } ?: return null
            TrainConnection(
                train = match,
                slackMinutes = match.totalMinutes - busArrival,
                isDepartingFromAihara = true,
                direction = trainDirection
            )
        } else {
            // Bus departs Aihara at busTotalMin -> train must arrive by busTotalMin - buffer
            val maxTrainMin = busTotalMin - buffer
            val minTrainMin = maxTrainMin - ARRIVAL_LOOKBACK_MINUTES
            val match = trains
                .filter { it.totalMinutes in minTrainMin..maxTrainMin }
                .maxByOrNull { it.totalMinutes }
                ?: return null
            TrainConnection(
                train = match,
                slackMinutes = busTotalMin - match.totalMinutes,
                isDepartingFromAihara = false,
                direction = trainDirection
            )
        }
    }

    private fun parseTimeToTotalMinutes(timeStr: String): Int? {
        val parts = timeStr.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        return (if (h < 4) h + 24 else h) * 60 + m
    }

    private fun loadTimetable(context: Context): Map<String, Map<String, List<TrainDepartureEntry>>>? {
        cachedTimetable?.let { return it }
        return synchronized(this) {
            cachedTimetable?.let { return@synchronized it }
            val loaded = runCatching {
                val raw = context.applicationContext.assets.open(ASSET_FILE)
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                val root = JSONObject(raw)
                val result = mutableMapOf<String, Map<String, List<TrainDepartureEntry>>>()
                for (dayKey in listOf("weekday", "holiday")) {
                    val dayObj = root.optJSONObject(dayKey) ?: continue
                    val dirMap = mutableMapOf<String, List<TrainDepartureEntry>>()
                    for (dirKey in listOf("toHachioji", "toYokohama")) {
                        val arr = dayObj.optJSONArray(dirKey) ?: continue
                        val list = buildList {
                            for (i in 0 until arr.length()) {
                                val obj = arr.optJSONObject(i) ?: continue
                                add(
                                    TrainDepartureEntry(
                                        hour = obj.optInt("h"),
                                        minute = obj.optInt("m"),
                                        timeStr = obj.optString("t"),
                                        destination = obj.optString("d"),
                                        trainType = obj.optString("ty", "各停")
                                    )
                                )
                            }
                        }.sortedBy { it.totalMinutes }
                        dirMap[dirKey] = list
                    }
                    result[dayKey] = dirMap
                }
                result
            }.getOrNull()
            cachedTimetable = loaded
            loaded
        }
    }
}
