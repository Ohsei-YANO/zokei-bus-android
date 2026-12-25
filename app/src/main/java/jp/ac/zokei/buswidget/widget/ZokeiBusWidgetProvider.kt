package jp.ac.zokei.buswidget.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import jp.ac.zokei.buswidget.MainActivity
import jp.ac.zokei.buswidget.R
import jp.ac.zokei.buswidget.data.BusDirection
import jp.ac.zokei.buswidget.data.RailwayStatus
import jp.ac.zokei.buswidget.data.WidgetRepository
import jp.ac.zokei.buswidget.data.WidgetSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ZokeiBusWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetUpdateWorker.schedulePeriodic(context)
        WidgetUpdateWorker.enqueueImmediate(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetUpdateWorker.cancelPeriodic(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        WidgetUpdateWorker.schedulePeriodic(context)

        val cached = WidgetRepository.getCachedSummary(context)
        appWidgetIds.forEach { widgetId ->
            val views = buildRemoteViews(context, cached, isRefreshing = cached == null)
            appWidgetManager.updateAppWidget(widgetId, views)
        }

        // Fetch fresh data immediately on update
        refreshImmediatelyAsync(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            updateAllWidgets(context, isRefreshing = true)
            refreshImmediatelyAsync(context)
        }
    }

    private fun refreshImmediatelyAsync(context: Context) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                WidgetRepository.fetchAndCache(appContext)
                updateAllWidgets(appContext, isRefreshing = false)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "jp.ac.zokei.buswidget.ACTION_REFRESH"

        fun updateAllWidgets(context: Context, isRefreshing: Boolean = false) {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val componentName = ComponentName(context, ZokeiBusWidgetProvider::class.java)
            val widgetIds = appWidgetManager.getAppWidgetIds(componentName)
            if (widgetIds.isEmpty()) return

            val summary = WidgetRepository.getCachedSummary(context)
            widgetIds.forEach { widgetId ->
                val views = buildRemoteViews(context, summary, isRefreshing)
                appWidgetManager.updateAppWidget(widgetId, views)
            }
        }

        fun formatMinutesUntil(minutes: Int?): String {
            if (minutes == null) return ""
            return when {
                minutes <= 0 -> "まもなく"
                minutes < 60 -> "あと${minutes}分"
                else -> {
                    val h = minutes / 60
                    val m = minutes % 60
                    if (m == 0) "あと${h}時間" else "あと${h}時間${m}分"
                }
            }
        }

        private fun buildRemoteViews(
            context: Context,
            summary: WidgetSummary?,
            isRefreshing: Boolean
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_zokei_bus)

            // Tap widget body -> open app & launch web timetable
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_OPEN_WEB, true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                context,
                1001,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openAppPendingIntent)

            // Tap refresh button -> immediate API fetch
            val refreshIntent = Intent(context, ZokeiBusWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            val refreshPendingIntent = PendingIntent.getBroadcast(
                context,
                1002,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.btn_refresh, refreshPendingIntent)

            if (summary == null) {
                views.setTextViewText(R.id.tv_schedule_label, "東京造形大バス")
                views.setTextViewText(
                    R.id.tv_updated_time,
                    if (isRefreshing) "更新中..." else "未取得"
                )
                bindLoadingOrErrorDirection(
                    views = views,
                    labelId = R.id.tv_from_station_label,
                    timeId = R.id.tv_from_station_time,
                    countdownId = R.id.tv_from_station_countdown,
                    subId = R.id.tv_from_station_sub,
                    statusId = R.id.tv_from_station_status,
                    label = "相原駅 → 大学",
                    isRefreshing = isRefreshing
                )
                bindLoadingOrErrorDirection(
                    views = views,
                    labelId = R.id.tv_from_univ_label,
                    timeId = R.id.tv_from_univ_time,
                    countdownId = R.id.tv_from_univ_countdown,
                    subId = R.id.tv_from_univ_sub,
                    statusId = R.id.tv_from_univ_status,
                    label = "大学 → 相原駅",
                    isRefreshing = isRefreshing
                )
                hideAllRailwayBadges(views)
                views.setViewVisibility(R.id.tv_railway_placeholder, View.VISIBLE)
                views.setTextViewText(
                    R.id.tv_railway_placeholder,
                    if (isRefreshing) "運行情報を取得中..." else "タップして最新情報を取得"
                )
                return views
            }

            // Header
            views.setTextViewText(R.id.tv_schedule_label, summary.bus.scheduleLabel)
            val updatedLabel = if (isRefreshing) {
                "更新中..."
            } else {
                "更新 ${summary.jst.time}"
            }
            views.setTextViewText(R.id.tv_updated_time, updatedLabel)

            // Left column: 相原駅 → 大学
            bindDirection(
                views = views,
                isSuspended = summary.bus.isSuspended,
                direction = summary.bus.fromStation,
                labelId = R.id.tv_from_station_label,
                timeId = R.id.tv_from_station_time,
                countdownId = R.id.tv_from_station_countdown,
                subId = R.id.tv_from_station_sub,
                statusId = R.id.tv_from_station_status
            )

            // Right column: 大学 → 相原駅
            bindDirection(
                views = views,
                isSuspended = summary.bus.isSuspended,
                direction = summary.bus.fromUniv,
                labelId = R.id.tv_from_univ_label,
                timeId = R.id.tv_from_univ_time,
                countdownId = R.id.tv_from_univ_countdown,
                subId = R.id.tv_from_univ_sub,
                statusId = R.id.tv_from_univ_status
            )

            // Bottom railway badges
            bindRailwayBadges(context, views, summary.railways)

            return views
        }

        private fun bindLoadingOrErrorDirection(
            views: RemoteViews,
            labelId: Int,
            timeId: Int,
            countdownId: Int,
            subId: Int,
            statusId: Int,
            label: String,
            isRefreshing: Boolean
        ) {
            views.setTextViewText(labelId, label)
            views.setViewVisibility(timeId, View.GONE)
            views.setViewVisibility(countdownId, View.GONE)
            views.setViewVisibility(statusId, View.VISIBLE)
            views.setTextViewText(statusId, if (isRefreshing) "読込中..." else "--:--")
            views.setTextViewText(subId, if (isRefreshing) "APIから取得中" else "更新ボタンを押してください")
        }

        private fun bindDirection(
            views: RemoteViews,
            isSuspended: Boolean,
            direction: BusDirection,
            labelId: Int,
            timeId: Int,
            countdownId: Int,
            subId: Int,
            statusId: Int
        ) {
            views.setTextViewText(labelId, direction.label)

            if (isSuspended) {
                views.setViewVisibility(timeId, View.GONE)
                views.setViewVisibility(countdownId, View.GONE)
                views.setViewVisibility(statusId, View.VISIBLE)
                views.setTextViewText(statusId, "本日運休")
                val nextText = direction.nextOperatingFirstBus?.let {
                    "次回: ${it.date} ${it.time}"
                } ?: "次回運行未定"
                views.setTextViewText(subId, nextText)
                return
            }

            if (direction.isAfterLastBus || direction.nextTime.isNullOrBlank()) {
                views.setViewVisibility(timeId, View.GONE)
                views.setViewVisibility(countdownId, View.GONE)
                views.setViewVisibility(statusId, View.VISIBLE)
                views.setTextViewText(statusId, "本日の運行終了")
                val nextText = direction.nextOperatingFirstBus?.let {
                    "次回: ${it.date} ${it.time}"
                } ?: "次回運行未定"
                views.setTextViewText(subId, nextText)
                return
            }

            // Normal operating state
            views.setViewVisibility(statusId, View.GONE)
            views.setViewVisibility(timeId, View.VISIBLE)
            views.setViewVisibility(countdownId, View.VISIBLE)

            views.setTextViewText(timeId, direction.nextTime)
            views.setTextViewText(countdownId, formatMinutesUntil(direction.minutesUntilNext))

            val following = direction.next.drop(1).take(2).map { it.time }
            val subText = if (following.isNotEmpty()) {
                "次 " + following.joinToString(" / ")
            } else {
                "最終便"
            }
            views.setTextViewText(subId, subText)
        }

        private fun hideAllRailwayBadges(views: RemoteViews) {
            views.setViewVisibility(R.id.badge_rail_1, View.GONE)
            views.setViewVisibility(R.id.badge_rail_2, View.GONE)
            views.setViewVisibility(R.id.badge_rail_3, View.GONE)
            views.setViewVisibility(R.id.badge_rail_more, View.GONE)
        }

        private fun bindRailwayBadges(
            context: Context,
            views: RemoteViews,
            railways: List<RailwayStatus>
        ) {
            hideAllRailwayBadges(views)

            if (railways.isEmpty()) {
                views.setViewVisibility(R.id.tv_railway_placeholder, View.VISIBLE)
                views.setTextViewText(R.id.tv_railway_placeholder, "路線未選択（アプリから設定）")
                return
            }

            views.setViewVisibility(R.id.tv_railway_placeholder, View.GONE)

            // Prioritize alerted lines (suspended > delay/resumed > info > normal) so disruptions are never hidden
            val sorted = railways.sortedBy { severityRank(it.level) }

            val maxDirectSlots = if (sorted.size <= 3) sorted.size else 2
            val slotIds = listOf(R.id.badge_rail_1, R.id.badge_rail_2, R.id.badge_rail_3)
            val compactMode = sorted.size > 1

            for (i in 0 until maxDirectSlots) {
                val rail = sorted[i]
                val badgeId = slotIds[i]
                views.setViewVisibility(badgeId, View.VISIBLE)
                val shortStatus = abbreviateStatus(rail.status, rail.level, compactMode)
                val text = if (compactMode) {
                    "● ${rail.shortName} $shortStatus"
                } else {
                    "● ${rail.shortName}  ${rail.status}"
                }
                applyBadgeStyle(context, views, badgeId, text, rail.level)
            }

            val remaining = sorted.drop(maxDirectSlots)
            if (remaining.isNotEmpty()) {
                views.setViewVisibility(R.id.badge_rail_more, View.VISIBLE)
                val worstLevel = remaining.minByOrNull { severityRank(it.level) }?.level ?: "normal"
                val alertCount = remaining.count { !it.isNormal }
                val text = if (alertCount > 0) {
                    "+${remaining.size}路線 (遅延等${alertCount})"
                } else {
                    "+${remaining.size}路線 平常"
                }
                applyBadgeStyle(context, views, R.id.badge_rail_more, text, worstLevel)
            }
        }

        private fun applyBadgeStyle(
            context: Context,
            views: RemoteViews,
            viewId: Int,
            text: String,
            level: String
        ) {
            val (bgRes, textColorRes) = when (level) {
                "normal" -> R.drawable.bg_badge_normal to R.color.badge_normal_text
                "delay", "resumed" -> R.drawable.bg_badge_delay to R.color.badge_delay_text
                "suspended" -> R.drawable.bg_badge_suspended to R.color.badge_suspended_text
                else -> R.drawable.bg_badge_info to R.color.badge_info_text
            }
            views.setInt(viewId, "setBackgroundResource", bgRes)
            views.setTextColor(viewId, ContextCompat.getColor(context, textColorRes))
            views.setTextViewText(viewId, text)
        }

        private fun severityRank(level: String): Int = when (level) {
            "suspended" -> 0
            "delay" -> 1
            "resumed" -> 2
            "info" -> 3
            "normal" -> 4
            else -> 5
        }

        private fun abbreviateStatus(status: String, level: String, compact: Boolean): String {
            if (!compact) return status
            return when (level) {
                "normal" -> "平常"
                "suspended" -> "見合せ"
                "delay" -> "遅延"
                "resumed" -> "再開"
                else -> status.take(4)
            }
        }
    }
}
