package jp.ac.zokei.buswidget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import jp.ac.zokei.buswidget.data.BusDirection
import jp.ac.zokei.buswidget.data.RailwayCatalog
import jp.ac.zokei.buswidget.data.RailwayStatus
import jp.ac.zokei.buswidget.data.WidgetRepository
import jp.ac.zokei.buswidget.data.WidgetSummary
import jp.ac.zokei.buswidget.databinding.ActivityMainBinding
import jp.ac.zokei.buswidget.widget.WidgetUpdateWorker
import jp.ac.zokei.buswidget.widget.ZokeiBusWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lineCheckBoxes = linkedMapOf<String, CheckBox>()
    private var suppressCheckboxListener = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WidgetUpdateWorker.schedulePeriodic(this)

        setupButtons()
        setupRailwayCheckboxes()
        renderPreview(WidgetRepository.getCachedSummary(this))
        refreshDataAndWidgets()

        if (intent?.getBooleanExtra(EXTRA_OPEN_WEB, false) == true) {
            intent.removeExtra(EXTRA_OPEN_WEB)
            openTimetableWebApp()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_WEB, false)) {
            intent.removeExtra(EXTRA_OPEN_WEB)
            openTimetableWebApp()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    private fun setupButtons() {
        binding.btnOpenWebApp.setOnClickListener {
            openTimetableWebApp()
        }

        binding.btnOpenInAppWebView.setOnClickListener {
            startActivity(Intent(this, WebViewActivity::class.java))
        }

        binding.btnRefreshNow.setOnClickListener {
            refreshDataAndWidgets(showToastOnDone = true)
        }

        val appWidgetManager = AppWidgetManager.getInstance(this)
        if (appWidgetManager.isRequestPinAppWidgetSupported) {
            binding.btnPinWidget.visibility = View.VISIBLE
            binding.btnPinWidget.setOnClickListener {
                val provider = ComponentName(this, ZokeiBusWidgetProvider::class.java)
                val requested = appWidgetManager.requestPinAppWidget(provider, null, null)
                if (!requested) {
                    Toast.makeText(
                        this,
                        "ホーム画面を長押ししてウィジェットを追加してください",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        } else {
            binding.btnPinWidget.visibility = View.GONE
        }
    }

    private fun setupRailwayCheckboxes() {
        val selectedIds = WidgetRepository.getSelectedLineIds(this).toSet()
        val container = binding.railwayCheckboxContainer
        container.removeAllViews()
        lineCheckBoxes.clear()

        val density = resources.displayMetrics.density
        val dotSize = (10 * density).toInt()
        val rowPaddingV = (6 * density).toInt()
        val dotMarginEnd = (10 * density).toInt()

        RailwayCatalog.ALL_OPTIONS.forEach { option ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, rowPaddingV, 0, rowPaddingV)
            }

            val dot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                    marginEnd = dotMarginEnd
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(runCatching { Color.parseColor(option.colorHex) }.getOrDefault(Color.GRAY))
                }
            }

            val checkBox = CheckBox(this).apply {
                text = option.name
                textSize = 15f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                buttonTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this@MainActivity, R.color.teal_accent)
                )
                isChecked = option.id in selectedIds
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
                setOnCheckedChangeListener { buttonView, isChecked ->
                    if (suppressCheckboxListener) return@setOnCheckedChangeListener
                    val currentSelected = lineCheckBoxes.filterValues { it.isChecked }.keys.toList()
                    if (currentSelected.isEmpty() && !isChecked) {
                        suppressCheckboxListener = true
                        buttonView.isChecked = true
                        suppressCheckboxListener = false
                        Toast.makeText(
                            this@MainActivity,
                            "少なくとも1路線を選択してください",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnCheckedChangeListener
                    }
                    WidgetRepository.setSelectedLineIds(this@MainActivity, currentSelected)
                    refreshDataAndWidgets(showToastOnDone = false)
                }
            }

            row.addView(dot)
            row.addView(checkBox)
            row.setOnClickListener { checkBox.toggle() }

            container.addView(row)
            lineCheckBoxes[option.id] = checkBox
        }
    }

    private fun refreshDataAndWidgets(showToastOnDone: Boolean = false) {
        binding.btnRefreshNow.isEnabled = false
        binding.tvPreviewUpdated.text = "更新中..."
        ZokeiBusWidgetProvider.updateAllWidgets(this, isRefreshing = true)

        uiScope.launch {
            val result = WidgetRepository.fetchAndCache(this@MainActivity)
            ZokeiBusWidgetProvider.updateAllWidgets(this@MainActivity, isRefreshing = false)
            binding.btnRefreshNow.isEnabled = true

            result.onSuccess { summary ->
                renderPreview(summary)
                if (showToastOnDone) {
                    Toast.makeText(this@MainActivity, "最新情報を更新しました", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                val cached = WidgetRepository.getCachedSummary(this@MainActivity)
                renderPreview(cached)
                if (cached == null) {
                    binding.tvPreviewUpdated.text = "取得エラー"
                }
                if (showToastOnDone) {
                    Toast.makeText(
                        this@MainActivity,
                        "取得に失敗しました: ${err.localizedMessage ?: "通信エラー"}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun renderPreview(summary: WidgetSummary?) {
        if (summary == null) {
            binding.tvPreviewSchedule.text = "データ未取得"
            binding.tvPreviewUpdated.text = "--:--"
            binding.tvPreviewNotice.visibility = View.GONE
            binding.tvPreviewStationMain.text = "--:--"
            binding.tvPreviewStationSub.text = "更新ボタンを押してください"
            binding.tvPreviewUnivMain.text = "--:--"
            binding.tvPreviewUnivSub.text = "更新ボタンを押してください"
            binding.previewRailwaysContainer.removeAllViews()
            return
        }

        binding.tvPreviewSchedule.text = summary.bus.scheduleLabel
        binding.tvPreviewUpdated.text = "更新 ${summary.jst.time} (${summary.jst.weekday})"

        if (!summary.bus.notice.isNullOrBlank()) {
            binding.tvPreviewNotice.visibility = View.VISIBLE
            binding.tvPreviewNotice.text = summary.bus.notice
        } else {
            binding.tvPreviewNotice.visibility = View.GONE
        }

        renderDirectionPreview(
            isSuspended = summary.bus.isSuspended,
            direction = summary.bus.fromStation,
            mainView = binding.tvPreviewStationMain,
            subView = binding.tvPreviewStationSub
        )
        renderDirectionPreview(
            isSuspended = summary.bus.isSuspended,
            direction = summary.bus.fromUniv,
            mainView = binding.tvPreviewUnivMain,
            subView = binding.tvPreviewUnivSub
        )

        renderRailwayPreviewList(summary.railways)
    }

    private fun renderDirectionPreview(
        isSuspended: Boolean,
        direction: BusDirection,
        mainView: TextView,
        subView: TextView
    ) {
        if (isSuspended) {
            mainView.text = "本日運休"
            subView.text = direction.nextOperatingFirstBus?.let {
                "次回: ${it.date} ${it.time}"
            } ?: "次回運行未定"
            return
        }
        if (direction.isAfterLastBus || direction.nextTime.isNullOrBlank()) {
            mainView.text = "運行終了"
            subView.text = direction.nextOperatingFirstBus?.let {
                "次回: ${it.date} ${it.time}"
            } ?: "次回運行未定"
            return
        }
        val countdown = ZokeiBusWidgetProvider.formatMinutesUntil(direction.minutesUntilNext)
        mainView.text = "${direction.nextTime}  ($countdown)"
        val nextTimes = direction.next.drop(1).take(2).map { it.time }
        subView.text = if (nextTimes.isNotEmpty()) {
            "次発: " + nextTimes.joinToString(" / ")
        } else {
            "最終便"
        }
    }

    private fun renderRailwayPreviewList(railways: List<RailwayStatus>) {
        val container = binding.previewRailwaysContainer
        container.removeAllViews()

        val density = resources.displayMetrics.density
        val padH = (10 * density).toInt()
        val padV = (6 * density).toInt()
        val marginBottom = (6 * density).toInt()

        railways.forEach { rail ->
            val (bgRes, textColorRes) = when (rail.level) {
                "normal" -> R.drawable.bg_badge_normal to R.color.badge_normal_text
                "delay", "resumed" -> R.drawable.bg_badge_delay to R.color.badge_delay_text
                "suspended" -> R.drawable.bg_badge_suspended to R.color.badge_suspended_text
                else -> R.drawable.bg_badge_info to R.color.badge_info_text
            }

            val badge = TextView(this).apply {
                text = "● ${rail.name}：${rail.status}"
                textSize = 13f
                setTextColor(ContextCompat.getColor(this@MainActivity, textColorRes))
                setBackgroundResource(bgRes)
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = marginBottom
                }
            }
            container.addView(badge)
        }
    }

    private fun openTimetableWebApp() {
        val uri = Uri.parse(WidgetRepository.WEB_APP_URL)
        try {
            val toolbarColor = ContextCompat.getColor(this, R.color.teal_primary)
            val colorParams = CustomTabColorSchemeParams.Builder()
                .setToolbarColor(toolbarColor)
                .build()
            val customTabsIntent = CustomTabsIntent.Builder()
                .setDefaultColorSchemeParams(colorParams)
                .setShowTitle(true)
                .build()
            customTabsIntent.launchUrl(this, uri)
        } catch (_: Exception) {
            startActivity(Intent(this, WebViewActivity::class.java))
        }
    }

    companion object {
        const val EXTRA_OPEN_WEB = "extra_open_web"
    }
}
