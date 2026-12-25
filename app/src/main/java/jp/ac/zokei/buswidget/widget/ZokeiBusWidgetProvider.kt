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
import jp.ac.zokei.buswidget.data.AiharaTrainTransferCalculator
import jp.ac.zokei.buswidget.data.BusDirection
import jp.ac.zokei.buswidget.data.BusRouteDirection
import jp.ac.zokei.buswidget.data.LocationDirectionResolver
import jp.ac.zokei.buswidget.data.RailwayStatus
import jp.ac.zokei.buswidget.data.TrainTransferDirection
import jp.ac.zokei.buswidget.data.WidgetDisplayMode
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

        refreshImmediatelyAsync(context, resetManualOverride = false)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH -> {
                WidgetRepository.setManualDirectionOverride(context, null)
                updateAllWidgets(context, isRefreshing = true)
                refreshImmediatelyAsync(context, resetManualOverride = true)
            }
            ACTION_TOGGLE_DIRECTION -> {
                val current = WidgetRepository.getEffectiveDirection(context)
                val next = current.opposite()
                val autoResolved = WidgetRepository.getLastResolvedDirection(context)
                if (next == autoResolved) {
                    WidgetRepository.setManualDirectionOverride(context, null)
                } else {
                    WidgetRepository.setManualDirectionOverride(context, next)
                }
                updateAllWidgets(context, isRefreshing = false)
            }
        }
    }

    private fun refreshImmediatelyAsync(context: Context, resetManualOverride: Boolean) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (resetManualOverride) {
                    WidgetRepository.setManualDirectionOverride(appContext, null)
                }
                if (WidgetRepository.getDisplayMode(appContext) == WidgetDisplayMode.AUTO_LOCATION_TWO_BUSES) {
                    LocationDirectionResolver.resolveAndSave(appContext)
                }
                WidgetRepository.fetchAndCache(appContext)
                updateAllWidgets(appContext, isRefreshing = false)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "jp.ac.zokei.buswidget.ACTION_REFRESH"
        const val ACTION_TOGGLE_DIRECTION = "jp.ac.zokei.buswidget.ACTION_TOGGLE_DIRECTION"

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
            val displayMode = WidgetRepository.getDisplayMode(context)

            // Tap widget body -> open full-screen web timetable app directly
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                context,
                1001,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openAppPendingIntent)

            // Tap refresh button -> immediate API + location fetch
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

            // Tap direction bar -> quick manual flip
            val toggleIntent = Intent(context, ZokeiBusWidgetProvider::class.java).apply {
                action = ACTION_TOGGLE_DIRECTION
            }
            val togglePendingIntent = PendingIntent.getBroadcast(
                context,
                1003,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.bar_direction_header, togglePendingIntent)

            if (summary == null) {
                views.setTextViewText(R.id.tv_schedule_label, "東京造形大バス")
                views.setTextViewText(
                    R.id.tv_updated_time,
                    if (isRefreshing) "更新中..." else "未取得"
                )
                views.setViewVisibility(R.id.bar_direction_header, View.GONE)
                views.setViewVisibility(R.id.card_right, View.VISIBLE)
                styleLeftCardAsSurfaceHigh(context, views)
                bindLoadingCard(views, true, "相原駅 → 大学", isRefreshing)
                bindLoadingCard(views, false, "大学 → 相原駅", isRefreshing)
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
            views.setTextViewText(
                R.id.tv_updated_time,
                if (isRefreshing) "更新中..." else "更新 ${summary.jst.time}"
            )

            // Body
            if (displayMode == WidgetDisplayMode.AUTO_LOCATION_TWO_BUSES) {
                bindAutoLocationTwoBusesMode(context, views, summary)
            } else {
                bindBothDirectionsMode(context, views, summary)
            }

            // Bottom railway badges
            bindRailwayBadges(context, views, summary.railways)

            return views
        }

        private fun styleLeftCardAsPrimaryContainer(context: Context, views: RemoteViews) {
            val onPrimaryCont = ContextCompat.getColor(context, R.color.widget_on_primary_container)
            val onPrimary = ContextCompat.getColor(context, R.color.widget_on_primary)
            val trainText = ContextCompat.getColor(context, R.color.widget_text_primary)

            views.setInt(R.id.card_left, "setBackgroundResource", R.drawable.bg_widget_primary_card)
            views.setTextColor(R.id.tv_left_label, onPrimaryCont)
            views.setTextColor(R.id.tv_left_time, onPrimaryCont)
            views.setTextColor(R.id.tv_left_sub, onPrimaryCont)
            views.setInt(R.id.tv_left_countdown, "setBackgroundResource", R.drawable.bg_countdown_pill_primary)
            views.setTextColor(R.id.tv_left_countdown, onPrimary)
            views.setInt(R.id.box_left_train, "setBackgroundResource", R.drawable.bg_train_pill_on_primary)
            views.setImageViewResource(R.id.iv_left_train_icon, R.drawable.ic_train)
            views.setTextColor(R.id.tv_left_train, trainText)
        }

        private fun styleLeftCardAsSurfaceHigh(context: Context, views: RemoteViews) {
            val textPrimary = ContextCompat.getColor(context, R.color.widget_text_primary)
            val textSecondary = ContextCompat.getColor(context, R.color.widget_text_secondary)
            val textMuted = ContextCompat.getColor(context, R.color.widget_text_muted)
            val onSecCont = ContextCompat.getColor(context, R.color.widget_on_secondary_container)
            val onTertCont = ContextCompat.getColor(context, R.color.widget_on_tertiary_container)

            views.setInt(R.id.card_left, "setBackgroundResource", R.drawable.bg_widget_direction_card)
            views.setTextColor(R.id.tv_left_label, textSecondary)
            views.setTextColor(R.id.tv_left_time, textPrimary)
            views.setTextColor(R.id.tv_left_sub, textMuted)
            views.setInt(R.id.tv_left_countdown, "setBackgroundResource", R.drawable.bg_countdown_pill)
            views.setTextColor(R.id.tv_left_countdown, onSecCont)
            views.setInt(R.id.box_left_train, "setBackgroundResource", R.drawable.bg_train_pill)
            views.setImageViewResource(R.id.iv_left_train_icon, R.drawable.ic_train_tertiary)
            views.setTextColor(R.id.tv_left_train, onTertCont)
        }

        private fun bindAutoLocationTwoBusesMode(
            context: Context,
            views: RemoteViews,
            summary: WidgetSummary
        ) {
            val manualOverride = WidgetRepository.getManualDirectionOverride(context)
            val resolution = WidgetRepository.getLastLocationResolution(context)
            val effectiveDir = manualOverride ?: resolution.direction

            val busDirection = when (effectiveDir) {
                BusRouteDirection.FROM_STATION -> summary.bus.fromStation
                BusRouteDirection.FROM_UNIV -> summary.bus.fromUniv
            }

            // Direction bar header (vector icon, no emoji)
            views.setViewVisibility(R.id.bar_direction_header, View.VISIBLE)
            val headerPrefix = if (manualOverride != null) {
                views.setImageViewResource(R.id.iv_direction_icon, R.drawable.ic_swap_horiz)
                "手動"
            } else if (resolution.usedLocation) {
                views.setImageViewResource(R.id.iv_direction_icon, R.drawable.ic_location_on)
                resolution.areaLabel
            } else {
                views.setImageViewResource(R.id.iv_direction_icon, R.drawable.ic_location_on)
                "自動"
            }
            views.setTextViewText(R.id.tv_active_direction, "$headerPrefix  ${busDirection.label}")
            views.setTextViewText(
                R.id.tv_direction_switch_hint,
                if (manualOverride != null) "自動に戻す" else "逆方面"
            )

            // M3 Primary Container emphasis for 1st bus
            styleLeftCardAsPrimaryContainer(context, views)

            if (summary.bus.isSuspended) {
                views.setViewVisibility(R.id.card_right, View.GONE)
                views.setTextViewText(R.id.tv_left_label, busDirection.label)
                views.setViewVisibility(R.id.tv_left_time, View.GONE)
                views.setViewVisibility(R.id.tv_left_countdown, View.GONE)
                views.setViewVisibility(R.id.box_left_train, View.GONE)
                views.setViewVisibility(R.id.tv_left_status, View.VISIBLE)
                views.setViewVisibility(R.id.tv_left_sub, View.VISIBLE)
                views.setTextViewText(R.id.tv_left_status, "本日運休")
                val nextText = busDirection.nextOperatingFirstBus?.let {
                    "次回運行: ${it.date} ${it.time} 始発"
                } ?: "次回運行未定"
                views.setTextViewText(R.id.tv_left_sub, nextText)
                return
            }

            if (busDirection.isAfterLastBus || busDirection.next.isEmpty()) {
                views.setViewVisibility(R.id.card_right, View.GONE)
                views.setTextViewText(R.id.tv_left_label, busDirection.label)
                views.setViewVisibility(R.id.tv_left_time, View.GONE)
                views.setViewVisibility(R.id.tv_left_countdown, View.GONE)
                views.setViewVisibility(R.id.box_left_train, View.GONE)
                views.setViewVisibility(R.id.tv_left_status, View.VISIBLE)
                views.setViewVisibility(R.id.tv_left_sub, View.VISIBLE)
                views.setTextViewText(R.id.tv_left_status, "本日の運行終了")
                val nextText = busDirection.nextOperatingFirstBus?.let {
                    "次回運行: ${it.date} ${it.time} 始発"
                } ?: "明日の始発待ち"
                views.setTextViewText(R.id.tv_left_sub, nextText)
                return
            }

            views.setViewVisibility(R.id.card_right, View.VISIBLE)

            val first = busDirection.next[0]
            val second = busDirection.next.getOrNull(1)
            val third = busDirection.next.getOrNull(2)
            val originStop = if (effectiveDir == BusRouteDirection.FROM_UNIV) "大学発" else "相原駅発"
            val trainDir = WidgetRepository.getTrainTransferDirection(context)
            val transferMin = WidgetRepository.getTransferMinutes(context)

            // Left card: 1st bus
            val firstTrain = if (trainDir != TrainTransferDirection.NONE) {
                AiharaTrainTransferCalculator.findConnection(
                    context, summary, effectiveDir, first.time, trainDir, transferMin
                )
            } else {
                null
            }
            views.setTextViewText(
                R.id.tv_left_label,
                if (second == null) "1本目（最終便）" else "1本目（次発）"
            )
            views.setViewVisibility(R.id.tv_left_status, View.GONE)
            views.setViewVisibility(R.id.tv_left_time, View.VISIBLE)
            views.setViewVisibility(R.id.tv_left_countdown, View.VISIBLE)
            views.setTextViewText(R.id.tv_left_time, first.time)
            views.setTextViewText(R.id.tv_left_countdown, formatMinutesUntil(first.minutesUntil))
            if (firstTrain != null) {
                views.setViewVisibility(R.id.box_left_train, View.VISIBLE)
                views.setTextViewText(R.id.tv_left_train, firstTrain.formatCompactWidgetText())
                views.setViewVisibility(R.id.tv_left_sub, View.GONE)
            } else {
                views.setViewVisibility(R.id.box_left_train, View.GONE)
                views.setViewVisibility(R.id.tv_left_sub, View.VISIBLE)
                views.setTextViewText(
                    R.id.tv_left_sub,
                    if (second == null) "$originStop（最終便）" else originStop
                )
            }

            // Right card: 2nd bus
            if (second != null) {
                val secondTrain = if (trainDir != TrainTransferDirection.NONE) {
                    AiharaTrainTransferCalculator.findConnection(
                        context, summary, effectiveDir, second.time, trainDir, transferMin
                    )
                } else {
                    null
                }
                val rightLabel = if (secondTrain != null && third != null) {
                    "2本目（次 ${third.time}）"
                } else {
                    "2本目（次々発）"
                }
                views.setTextViewText(R.id.tv_right_label, rightLabel)
                views.setViewVisibility(R.id.tv_right_status, View.GONE)
                views.setViewVisibility(R.id.tv_right_time, View.VISIBLE)
                views.setViewVisibility(R.id.tv_right_countdown, View.VISIBLE)
                views.setTextViewText(R.id.tv_right_time, second.time)
                views.setTextViewText(R.id.tv_right_countdown, formatMinutesUntil(second.minutesUntil))
                if (secondTrain != null) {
                    views.setViewVisibility(R.id.box_right_train, View.VISIBLE)
                    views.setTextViewText(R.id.tv_right_train, secondTrain.formatCompactWidgetText())
                    views.setViewVisibility(R.id.tv_right_sub, View.GONE)
                } else {
                    views.setViewVisibility(R.id.box_right_train, View.GONE)
                    views.setViewVisibility(R.id.tv_right_sub, View.VISIBLE)
                    val thirdText = if (third != null) "3本目 ${third.time}" else "この便が最終"
                    views.setTextViewText(R.id.tv_right_sub, thirdText)
                }
            } else {
                views.setTextViewText(R.id.tv_right_label, "2本目（次々発）")
                views.setViewVisibility(R.id.tv_right_time, View.GONE)
                views.setViewVisibility(R.id.tv_right_countdown, View.GONE)
                views.setViewVisibility(R.id.box_right_train, View.GONE)
                views.setViewVisibility(R.id.tv_right_status, View.VISIBLE)
                views.setViewVisibility(R.id.tv_right_sub, View.VISIBLE)
                views.setTextViewText(R.id.tv_right_status, "2本目なし")
                views.setTextViewText(R.id.tv_right_sub, "左の便が最終便です")
            }
        }

        private fun bindBothDirectionsMode(
            context: Context,
            views: RemoteViews,
            summary: WidgetSummary
        ) {
            views.setViewVisibility(R.id.bar_direction_header, View.GONE)
            views.setViewVisibility(R.id.card_right, View.VISIBLE)
            styleLeftCardAsSurfaceHigh(context, views)

            bindDirectionCard(
                context = context,
                views = views,
                summary = summary,
                isLeft = true,
                routeDirection = BusRouteDirection.FROM_STATION,
                isSuspended = summary.bus.isSuspended,
                direction = summary.bus.fromStation
            )
            bindDirectionCard(
                context = context,
                views = views,
                summary = summary,
                isLeft = false,
                routeDirection = BusRouteDirection.FROM_UNIV,
                isSuspended = summary.bus.isSuspended,
                direction = summary.bus.fromUniv
            )
        }

        private fun bindLoadingCard(
            views: RemoteViews,
            isLeft: Boolean,
            label: String,
            isRefreshing: Boolean
        ) {
            val labelId = if (isLeft) R.id.tv_left_label else R.id.tv_right_label
            val timeId = if (isLeft) R.id.tv_left_time else R.id.tv_right_time
            val countdownId = if (isLeft) R.id.tv_left_countdown else R.id.tv_right_countdown
            val trainBoxId = if (isLeft) R.id.box_left_train else R.id.box_right_train
            val statusId = if (isLeft) R.id.tv_left_status else R.id.tv_right_status
            val subId = if (isLeft) R.id.tv_left_sub else R.id.tv_right_sub

            views.setTextViewText(labelId, label)
            views.setViewVisibility(timeId, View.GONE)
            views.setViewVisibility(countdownId, View.GONE)
            views.setViewVisibility(trainBoxId, View.GONE)
            views.setViewVisibility(statusId, View.VISIBLE)
            views.setViewVisibility(subId, View.VISIBLE)
            views.setTextViewText(statusId, if (isRefreshing) "読込中..." else "--:--")
            views.setTextViewText(subId, if (isRefreshing) "APIから取得中" else "更新ボタンを押してください")
        }

        private fun bindDirectionCard(
            context: Context,
            views: RemoteViews,
            summary: WidgetSummary,
            isLeft: Boolean,
            routeDirection: BusRouteDirection,
            isSuspended: Boolean,
            direction: BusDirection
        ) {
            val labelId = if (isLeft) R.id.tv_left_label else R.id.tv_right_label
            val timeId = if (isLeft) R.id.tv_left_time else R.id.tv_right_time
            val countdownId = if (isLeft) R.id.tv_left_countdown else R.id.tv_right_countdown
            val trainBoxId = if (isLeft) R.id.box_left_train else R.id.box_right_train
            val trainTextId = if (isLeft) R.id.tv_left_train else R.id.tv_right_train
            val statusId = if (isLeft) R.id.tv_left_status else R.id.tv_right_status
            val subId = if (isLeft) R.id.tv_left_sub else R.id.tv_right_sub

            views.setTextViewText(labelId, direction.label)

            if (isSuspended) {
                views.setViewVisibility(timeId, View.GONE)
                views.setViewVisibility(countdownId, View.GONE)
                views.setViewVisibility(trainBoxId, View.GONE)
                views.setViewVisibility(statusId, View.VISIBLE)
                views.setViewVisibility(subId, View.VISIBLE)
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
                views.setViewVisibility(trainBoxId, View.GONE)
                views.setViewVisibility(statusId, View.VISIBLE)
                views.setViewVisibility(subId, View.VISIBLE)
                views.setTextViewText(statusId, "本日の運行終了")
                val nextText = direction.nextOperatingFirstBus?.let {
                    "次回: ${it.date} ${it.time}"
                } ?: "次回運行未定"
                views.setTextViewText(subId, nextText)
                return
            }

            views.setViewVisibility(statusId, View.GONE)
            views.setViewVisibility(timeId, View.VISIBLE)
            views.setViewVisibility(countdownId, View.VISIBLE)

            views.setTextViewText(timeId, direction.nextTime)
            views.setTextViewText(countdownId, formatMinutesUntil(direction.minutesUntilNext))

            val trainDir = WidgetRepository.getTrainTransferDirection(context)
            val transferMin = WidgetRepository.getTransferMinutes(context)
            val connection = if (trainDir != TrainTransferDirection.NONE) {
                AiharaTrainTransferCalculator.findConnection(
                    context, summary, routeDirection, direction.nextTime, trainDir, transferMin
                )
            } else {
                null
            }

            val following = direction.next.drop(1).take(2).map { it.time }
            if (connection != null) {
                views.setViewVisibility(trainBoxId, View.VISIBLE)
                views.setTextViewText(trainTextId, connection.formatCompactWidgetText())
                views.setViewVisibility(subId, View.GONE)
            } else {
                views.setViewVisibility(trainBoxId, View.GONE)
                views.setViewVisibility(subId, View.VISIBLE)
                val subText = if (following.isNotEmpty()) {
                    "次 " + following.joinToString(" / ")
                } else {
                    "最終便"
                }
                views.setTextViewText(subId, subText)
            }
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

            val sorted = railways.sortedBy { severityRank(it.level) }
            val maxDirectSlots = if (sorted.size <= 3) sorted.size else 2
            val slots = listOf(
                Triple(R.id.badge_rail_1, R.id.iv_rail_1_icon, R.id.tv_rail_1),
                Triple(R.id.badge_rail_2, R.id.iv_rail_2_icon, R.id.tv_rail_2),
                Triple(R.id.badge_rail_3, R.id.iv_rail_3_icon, R.id.tv_rail_3)
            )
            val compactMode = sorted.size > 1

            for (i in 0 until maxDirectSlots) {
                val rail = sorted[i]
                val (containerId, iconId, textId) = slots[i]
                views.setViewVisibility(containerId, View.VISIBLE)
                val shortStatus = abbreviateStatus(rail.status, rail.level, compactMode)
                val text = if (compactMode) {
                    "${rail.shortName} $shortStatus"
                } else {
                    "${rail.shortName}  ${rail.status}"
                }
                applyBadgeStyle(context, views, containerId, iconId, textId, text, rail.level)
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
                applyBadgeStyle(
                    context,
                    views,
                    R.id.badge_rail_more,
                    R.id.iv_rail_more_icon,
                    R.id.tv_rail_more,
                    text,
                    worstLevel
                )
            }
        }

        private fun applyBadgeStyle(
            context: Context,
            views: RemoteViews,
            containerId: Int,
            iconId: Int,
            textId: Int,
            text: String,
            level: String
        ) {
            val (bgRes, iconRes, textColorRes) = when (level) {
                "normal" -> Triple(R.drawable.bg_badge_normal, R.drawable.ic_status_normal, R.color.badge_normal_text)
                "delay", "resumed" -> Triple(R.drawable.bg_badge_delay, R.drawable.ic_status_delay, R.color.badge_delay_text)
                "suspended" -> Triple(R.drawable.bg_badge_suspended, R.drawable.ic_status_suspended, R.color.badge_suspended_text)
                else -> Triple(R.drawable.bg_badge_info, R.drawable.ic_status_info, R.color.badge_info_text)
            }
            views.setInt(containerId, "setBackgroundResource", bgRes)
            views.setImageViewResource(iconId, iconRes)
            views.setTextColor(textId, ContextCompat.getColor(context, textColorRes))
            views.setTextViewText(textId, text)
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
