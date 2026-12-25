package jp.ac.zokei.buswidget

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import jp.ac.zokei.buswidget.data.AppUpdater
import jp.ac.zokei.buswidget.data.BusDirection
import jp.ac.zokei.buswidget.data.LocationDirectionResolver
import jp.ac.zokei.buswidget.data.RailwayCatalog
import jp.ac.zokei.buswidget.data.RailwayStatus
import jp.ac.zokei.buswidget.data.ReleaseInfo
import jp.ac.zokei.buswidget.data.WidgetDisplayMode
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
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lineCheckBoxes = linkedMapOf<String, CheckBox>()
    private var suppressCheckboxListener = false
    private var suppressModeListener = false
    private var latestAvailableRelease: ReleaseInfo? = null
    private var pendingInstallApk: File? = null
    private var isDownloadingUpdate = false

    private val requestLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            Toast.makeText(this, "位置情報を許可しました。現在地から方面を判定します", Toast.LENGTH_SHORT).show()
            WidgetRepository.setManualDirectionOverride(this, null)
            refreshDataAndWidgets(showToastOnDone = false)
        } else {
            Toast.makeText(this, "位置情報が許可されませんでした（手動切替は利用可能です）", Toast.LENGTH_LONG).show()
            updateLocationStatusUi()
        }
    }

    private val requestBackgroundLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            Toast.makeText(this, "バックグラウンド位置情報を許可しました", Toast.LENGTH_SHORT).show()
        }
        updateLocationStatusUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WidgetUpdateWorker.schedulePeriodic(this)

        setupButtons()
        setupDisplayModeControls()
        setupRailwayCheckboxes()
        setupUpdateSection()
        renderPreview(WidgetRepository.getCachedSummary(this))
        updateLocationStatusUi()
        refreshDataAndWidgets()
        checkForAppUpdates(userInitiated = false)

        if (intent?.getBooleanExtra(EXTRA_OPEN_WEB, false) == true) {
            intent.removeExtra(EXTRA_OPEN_WEB)
            openTimetableWebApp()
        }
    }

    override fun onResume() {
        super.onResume()
        updateLocationStatusUi()

        val apkToInstall = pendingInstallApk
        if (apkToInstall != null && apkToInstall.exists() && packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = null
            launchApkInstaller(apkToInstall)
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
            WidgetRepository.setManualDirectionOverride(this, null)
            refreshDataAndWidgets(showToastOnDone = true)
        }

        binding.btnRequestLocation.setOnClickListener {
            requestLocationLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }

        binding.btnRequestBgLocation.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Android 11+ opens app permission settings directly or prompts background permission
                try {
                    requestBackgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                } catch (_: Exception) {
                    openAppSettings()
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                requestBackgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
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

    private fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        )
        startActivity(intent)
    }

    private fun setupDisplayModeControls() {
        val currentMode = WidgetRepository.getDisplayMode(this)
        suppressModeListener = true
        when (currentMode) {
            WidgetDisplayMode.AUTO_LOCATION_TWO_BUSES ->
                binding.radioModeAutoLocation.isChecked = true
            WidgetDisplayMode.BOTH_DIRECTIONS ->
                binding.radioModeBothDirections.isChecked = true
        }
        suppressModeListener = false

        binding.radioGroupDisplayMode.setOnCheckedChangeListener { _, checkedId ->
            if (suppressModeListener) return@setOnCheckedChangeListener
            val newMode = when (checkedId) {
                R.id.radio_mode_both_directions -> WidgetDisplayMode.BOTH_DIRECTIONS
                else -> WidgetDisplayMode.AUTO_LOCATION_TWO_BUSES
            }
            WidgetRepository.setDisplayMode(this, newMode)
            WidgetRepository.setManualDirectionOverride(this, null)
            updateLocationStatusUi()
            refreshDataAndWidgets(showToastOnDone = false)
        }
    }

    private fun updateLocationStatusUi() {
        val hasFg = LocationDirectionResolver.hasLocationPermission(this)
        val hasBg = LocationDirectionResolver.hasBackgroundLocationPermission(this)
        val resolution = WidgetRepository.getLastLocationResolution(this)
        val manual = WidgetRepository.getManualDirectionOverride(this)
        val effectiveDir = manual ?: resolution.direction

        if (!hasFg) {
            binding.tvLocationStatus.text =
                "位置情報：未許可\n許可すると大学キャンパス付近で「大学 → 相原駅」、それ以外で「相原駅 → 大学」に自動で切り替わります。"
            binding.btnRequestLocation.visibility = View.VISIBLE
            binding.btnRequestBgLocation.visibility = View.GONE
            return
        }

        binding.btnRequestLocation.visibility = View.GONE
        binding.btnRequestBgLocation.visibility =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !hasBg) View.VISIBLE else View.GONE

        val distText = resolution.distanceToUnivMeters?.let { distM ->
            if (distM >= 1000) {
                String.format("大学まで約 %.1fkm", distM / 1000.0)
            } else {
                "大学まで約 ${distM}m"
            }
        } ?: "距離未計測"

        val bgNote = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !hasBg) {
            "\n※ 15分ごとの自動更新でも位置判定するには「常に許可」がおすすめです"
        } else {
            ""
        }

        val overrideNote = if (manual != null) "（ウィジェットで手動反転中）" else ""
        binding.tvLocationStatus.text =
            "📍 ${resolution.areaLabel}（$distText）→ 表示方面：「${effectiveDir.label}」$overrideNote$bgNote"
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
            if (WidgetRepository.getDisplayMode(this@MainActivity) == WidgetDisplayMode.AUTO_LOCATION_TWO_BUSES) {
                LocationDirectionResolver.resolveAndSave(this@MainActivity)
            }
            val result = WidgetRepository.fetchAndCache(this@MainActivity)
            ZokeiBusWidgetProvider.updateAllWidgets(this@MainActivity, isRefreshing = false)
            binding.btnRefreshNow.isEnabled = true
            updateLocationStatusUi()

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

    private fun setupUpdateSection() {
        binding.tvAppVersion.text = "v${BuildConfig.VERSION_NAME}"

        binding.btnCheckUpdate.setOnClickListener {
            checkForAppUpdates(userInitiated = true)
        }

        binding.btnOpenReleases.setOnClickListener {
            openUrlInCustomTab(AppUpdater.GITHUB_RELEASES_URL)
        }

        binding.btnDownloadAndInstall.setOnClickListener {
            val release = latestAvailableRelease ?: return@setOnClickListener
            if (!isDownloadingUpdate) {
                downloadAndInstallUpdate(release)
            }
        }
    }

    private fun checkForAppUpdates(userInitiated: Boolean) {
        binding.btnCheckUpdate.isEnabled = false
        if (userInitiated) {
            binding.tvUpdateCheckStatus.text = "最新バージョンを確認中..."
        }

        uiScope.launch {
            val result = AppUpdater.checkLatestRelease()
            binding.btnCheckUpdate.isEnabled = true

            result.onSuccess { release ->
                if (release.hasUpdate) {
                    latestAvailableRelease = release
                    binding.cardUpdateBanner.visibility = View.VISIBLE
                    binding.tvUpdateBannerTitle.text =
                        "新しいバージョン ${release.tagName} が利用可能です"
                    binding.tvUpdateBannerNotes.text = release.releaseNotes.ifBlank {
                        "最新の APK をダウンロードしてそのまま上書き更新できます。"
                    }
                    binding.tvUpdateCheckStatus.text =
                        "最新版 ${release.tagName} が公開されています（上部のボタンから更新可能）"
                } else {
                    latestAvailableRelease = null
                    binding.cardUpdateBanner.visibility = View.GONE
                    binding.tvUpdateCheckStatus.text =
                        "最新バージョン（v${BuildConfig.VERSION_NAME}）を利用中です"
                    if (userInitiated) {
                        Toast.makeText(this@MainActivity, "すでに最新バージョンです", Toast.LENGTH_SHORT).show()
                    }
                }
            }.onFailure { err ->
                if (userInitiated) {
                    binding.tvUpdateCheckStatus.text =
                        "確認に失敗しました: ${err.localizedMessage ?: "通信エラー"}"
                    Toast.makeText(this@MainActivity, "アップデート確認に失敗しました", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun downloadAndInstallUpdate(release: ReleaseInfo) {
        isDownloadingUpdate = true
        binding.btnDownloadAndInstall.isEnabled = false
        binding.btnDownloadAndInstall.text = "ダウンロード中..."
        binding.progressUpdateDownload.visibility = View.VISIBLE
        binding.progressUpdateDownload.isIndeterminate = release.apkSizeBytes <= 0L
        binding.progressUpdateDownload.progress = 0
        binding.tvUpdateDownloadStatus.visibility = View.VISIBLE
        binding.tvUpdateDownloadStatus.text = "APK をダウンロードしています..."

        uiScope.launch {
            val result = AppUpdater.downloadApk(this@MainActivity, release) { downloaded, total ->
                withContext(Dispatchers.Main) {
                    if (total > 0L) {
                        val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                        binding.progressUpdateDownload.isIndeterminate = false
                        binding.progressUpdateDownload.progress = percent
                        val dlMb = downloaded / (1024.0 * 1024.0)
                        val totalMb = total / (1024.0 * 1024.0)
                        binding.tvUpdateDownloadStatus.text =
                            String.format("ダウンロード中... %d%% (%.1f / %.1f MB)", percent, dlMb, totalMb)
                    } else {
                        val dlMb = downloaded / (1024.0 * 1024.0)
                        binding.tvUpdateDownloadStatus.text =
                            String.format("ダウンロード中... %.1f MB", dlMb)
                    }
                }
            }

            isDownloadingUpdate = false
            binding.btnDownloadAndInstall.isEnabled = true

            result.onSuccess { apkFile ->
                binding.progressUpdateDownload.visibility = View.GONE
                binding.btnDownloadAndInstall.text = "インストール画面を開く"
                binding.tvUpdateDownloadStatus.text = "ダウンロード完了！インストールを開始します..."
                startInstallWithPermissionCheck(apkFile)
            }.onFailure { err ->
                binding.progressUpdateDownload.visibility = View.GONE
                binding.btnDownloadAndInstall.text = "もう一度ダウンロードする"
                binding.tvUpdateDownloadStatus.text =
                    "ダウンロードに失敗しました: ${err.localizedMessage ?: "通信エラー"}"
                Toast.makeText(this@MainActivity, "APKのダウンロードに失敗しました", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startInstallWithPermissionCheck(apkFile: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = apkFile
            Toast.makeText(
                this,
                "「この提供元のアプリを許可」をONにして戻ると自動で更新画面が開きます",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }
        launchApkInstaller(apkFile)
    }

    private fun launchApkInstaller(apkFile: File) {
        try {
            startActivity(AppUpdater.buildInstallIntent(this, apkFile))
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "インストーラの起動に失敗しました: ${e.localizedMessage}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openTimetableWebApp() {
        openUrlInCustomTab(WidgetRepository.WEB_APP_URL)
    }

    private fun openUrlInCustomTab(url: String) {
        val uri = Uri.parse(url)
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
            if (url == WidgetRepository.WEB_APP_URL) {
                startActivity(Intent(this, WebViewActivity::class.java))
            } else {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_WEB = "extra_open_web"
    }
}
