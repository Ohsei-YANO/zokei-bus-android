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
    val DEFAULT_LINE_IDS: List<String> = listOf("yokohama", "chuo-rapid", "keio-sagamihara")

    // Major commuter lines shown in manual picker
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

    // Complete 58-line Japanese catalog matching zokei-timetable PWA
    val FULL_CATALOG_BY_ID: Map<String, RailwayOption> = listOf(
        RailwayOption("yokohama", "JR 横浜線", "横浜線", "#80C342"),
        RailwayOption("chuo-rapid", "JR 中央線快速", "中央線快速", "#F15A22"),
        RailwayOption("keio-sagamihara", "京王 相模原線", "京王相模原線", "#DD0077"),
        RailwayOption("keio-line", "京王線・高尾線", "京王線", "#DD0077"),
        RailwayOption("sagami", "JR 相模線", "相模線", "#009793"),
        RailwayOption("yamanote", "JR 山手線", "山手線", "#80C241"),
        RailwayOption("keihin-negishi", "JR 京浜東北・根岸線", "京浜東北線", "#00B2E5"),
        RailwayOption("chuo-sobu", "JR 中央・総武各駅停車", "総武各駅", "#FFD400"),
        RailwayOption("tokaido", "JR 東海道線", "東海道線", "#F68B1E"),
        RailwayOption("shonan-shinjuku", "JR 湘南新宿ライン", "湘南新宿ライン", "#E21F26"),
        RailwayOption("yokosuka", "JR 横須賀線", "横須賀線", "#0070B9"),
        RailwayOption("sobu-rapid", "JR 総武快速線", "総武快速線", "#0070B9"),
        RailwayOption("saikyo", "JR 埼京線・川越線", "埼京線", "#00AC9A"),
        RailwayOption("joban-rapid", "JR 常磐線快速", "常磐線快速", "#00B261"),
        RailwayOption("nambu", "JR 南武線", "南武線", "#FFD400"),
        RailwayOption("musashino", "JR 武蔵野線", "武蔵野線", "#F15A22"),
        RailwayOption("ome", "JR 青梅線", "青梅線", "#F15A22"),
        RailwayOption("kawagoe", "JR 川越線", "川越線", "#00AC9A"),
        RailwayOption("hachiko", "JR 八高線", "八高線", "#A8A39D"),
        RailwayOption("keio-inokashira", "京王 井の頭線", "井の頭線", "#1D4B9E"),
        RailwayOption("odakyu-odawara", "小田急 小田原線", "小田急線", "#2288CC"),
        RailwayOption("odakyu-enoshima", "小田急 江ノ島線", "小田急江ノ島線", "#2288CC"),
        RailwayOption("odakyu-tama", "小田急 多摩線", "小田急多摩線", "#2288CC"),
        RailwayOption("tokyu-denentoshi", "東急 田園都市線", "田園都市線", "#20A288"),
        RailwayOption("tokyu-toyoko", "東急 東横線", "東横線", "#DA0442"),
        RailwayOption("tokyu-oimachi", "東急 大井町線", "大井町線", "#F18D00"),
        RailwayOption("tokyu-meguro", "東急 目黒線", "目黒線", "#009CD2"),
        RailwayOption("tokyu-ikegami", "東急 池上線", "池上線", "#E85298"),
        RailwayOption("tokyu-tamagawa", "東急 多摩川線", "東急多摩川線", "#AE0378"),
        RailwayOption("tokyu-shinyokohama", "東急 新横浜線", "東急新横浜線", "#890D84"),
        RailwayOption("minatomirai", "みなとみらい線", "みなとみらい線", "#09357F"),
        RailwayOption("sotetsu-main", "相鉄線（本線）", "相鉄線", "#0068B7"),
        RailwayOption("sotetsu-izumino", "相鉄 いずみ野線", "相鉄いずみ野線", "#0068B7"),
        RailwayOption("sotetsu-shinyokohama", "相鉄 新横浜線", "相鉄新横浜線", "#0068B7"),
        RailwayOption("keikyu", "京急線（本線・空港線）", "京急線", "#E8334A"),
        RailwayOption("seibu-ikebukuro", "西武 池袋線", "西武池袋線", "#F1891C"),
        RailwayOption("seibu-shinjuku", "西武 新宿線", "西武新宿線", "#00A0E9"),
        RailwayOption("seibu-haijima", "西武 拝島線", "西武拝島線", "#00A0E9"),
        RailwayOption("seibu-kokubunji", "西武 国分寺線", "西武国分寺線", "#00A650"),
        RailwayOption("seibu-tamako", "西武 多摩湖線", "西武多摩湖線", "#F7A800"),
        RailwayOption("tobu-skytree", "東武 スカイツリーライン", "スカイツリーライン", "#0F6CC3"),
        RailwayOption("tobu-tojo", "東武 東上線", "東武東上線", "#004098"),
        RailwayOption("tobu-urban-park", "東武 アーバンパークライン", "アーバンパークライン", "#40B3E5"),
        RailwayOption("tokyo-metro-tozai", "東京メトロ 東西線", "東西線", "#009BBF"),
        RailwayOption("tokyo-metro-marunouchi", "東京メトロ 丸ノ内線", "丸ノ内線", "#F62E36"),
        RailwayOption("tokyo-metro-hibiya", "東京メトロ 日比谷線", "日比谷線", "#B5B5AC"),
        RailwayOption("tokyo-metro-chiyoda", "東京メトロ 千代田線", "千代田線", "#00BB85"),
        RailwayOption("tokyo-metro-ginza", "東京メトロ 銀座線", "銀座線", "#FF9500"),
        RailwayOption("tokyo-metro-yurakucho", "東京メトロ 有楽町線", "有楽町線", "#C1A470"),
        RailwayOption("tokyo-metro-hanzomon", "東京メトロ 半蔵門線", "半蔵門線", "#8F76D6"),
        RailwayOption("tokyo-metro-fukutoshin", "東京メトロ 副都心線", "副都心線", "#9C5E31"),
        RailwayOption("tokyo-metro-namboku", "東京メトロ 南北線", "南北線", "#00AC9B"),
        RailwayOption("toei-oedo", "都営 大江戸線", "都営大江戸線", "#B6007A"),
        RailwayOption("toei-shinjuku", "都営 新宿線", "都営新宿線", "#6CBB5A"),
        RailwayOption("toei-asakusa", "都営 浅草線", "都営浅草線", "#E85298"),
        RailwayOption("toei-mita", "都営 三田線", "都営三田線", "#0079C2"),
        RailwayOption("yokohama-subway-blue", "横浜市営地下鉄 ブルーライン", "ブルーライン", "#005BAC"),
        RailwayOption("yokohama-subway-green", "横浜市営地下鉄 グリーンライン", "グリーンライン", "#009A44")
    ).associateBy { it.id }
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
