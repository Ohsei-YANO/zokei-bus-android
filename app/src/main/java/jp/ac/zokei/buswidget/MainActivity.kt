package jp.ac.zokei.buswidget

import android.Manifest
import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import jp.ac.zokei.buswidget.data.AppUpdater
import jp.ac.zokei.buswidget.data.LocationDirectionResolver
import jp.ac.zokei.buswidget.data.RailwayCatalog
import jp.ac.zokei.buswidget.data.ReleaseInfo
import jp.ac.zokei.buswidget.data.TrainTransferDirection
import jp.ac.zokei.buswidget.data.WidgetDisplayMode
import jp.ac.zokei.buswidget.data.WidgetRepository
import jp.ac.zokei.buswidget.databinding.ActivityMainBinding
import jp.ac.zokei.buswidget.widget.WidgetUpdateWorker
import jp.ac.zokei.buswidget.widget.ZokeiBusWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var latestAvailableRelease: ReleaseInfo? = null
    private var pendingInstallApk: File? = null
    private var updateStatus: String = "idle"
    private var updateMessage: String = "GitHub Releases から最新版を確認できます"
    private var downloadProgress: Int = -1
    private var isDownloadingUpdate = false
    private var isRefreshingWidget = false

    private val requestLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            Toast.makeText(this, "位置情報を許可しました。現在地から方面を判定します", Toast.LENGTH_SHORT).show()
            WidgetRepository.setManualDirectionOverride(this, null)
            refreshWidgetsAndLocation(showToast = false)
        } else {
            Toast.makeText(this, "位置情報が許可されませんでした", Toast.LENGTH_SHORT).show()
            pushStateToWeb()
        }
    }

    private val requestBackgroundLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            Toast.makeText(this, "バックグラウンド位置情報を許可しました", Toast.LENGTH_SHORT).show()
        }
        pushStateToWeb()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemBarInsets()
        WidgetUpdateWorker.schedulePeriodic(this)

        setupControls()
        setupWebView()
        setupBackNavigation()

        if (savedInstanceState != null) {
            binding.webView.restoreState(savedInstanceState)
        } else {
            binding.webView.loadUrl(WidgetRepository.WEB_APP_URL)
        }

        refreshWidgetsAndLocation(showToast = false)
        checkForAppUpdates(userInitiated = false)
    }

    override fun onResume() {
        super.onResume()
        pushStateToWeb()

        val apkToInstall = pendingInstallApk
        if (apkToInstall != null && apkToInstall.exists() && packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = null
            launchApkInstaller(apkToInstall)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.webView.saveState(outState)
    }

    override fun onDestroy() {
        uiScope.cancel()
        binding.webView.removeJavascriptInterface(JS_BRIDGE_NAME)
        binding.webView.destroy()
        super.onDestroy()
    }

    private fun applySystemBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainRoot) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun syncSystemBarsWithWebTheme(isDark: Boolean) {
        val bgColor = if (isDark) Color.parseColor("#0E1012") else Color.parseColor("#F6F5F0")
        binding.mainRoot.setBackgroundColor(bgColor)
        @Suppress("DEPRECATION")
        window.statusBarColor = bgColor
        @Suppress("DEPRECATION")
        window.navigationBarColor = bgColor
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark
    }

    private fun setupControls() {
        binding.btnRetryWeb.setOnClickListener {
            binding.layoutErrorOverlay.visibility = View.GONE
            binding.webView.loadUrl(WidgetRepository.WEB_APP_URL)
        }
        binding.btnTopUpdateAction.setOnClickListener {
            val release = latestAvailableRelease ?: return@setOnClickListener
            if (!isDownloadingUpdate) {
                downloadAndInstallUpdate(release)
            }
        }
        binding.btnTopUpdateDismiss.setOnClickListener {
            binding.barUpdateAvailable.visibility = View.GONE
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setGeolocationEnabled(true)
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = "$userAgentString ZokeiBusAndroid/${BuildConfig.VERSION_NAME}"
        }

        binding.webView.addJavascriptInterface(ZokeiAndroidBridge(), JS_BRIDGE_NAME)

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return false
                val host = url.host ?: return false
                if (host.equals(WEB_APP_HOST, ignoreCase = true)) {
                    return false
                }
                openExternalUrl(url)
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                binding.layoutErrorOverlay.visibility = View.GONE
                binding.progressBar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                binding.progressBar.visibility = View.GONE
                injectAndroidSettingsIntegration(view)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    binding.progressBar.visibility = View.GONE
                    binding.layoutErrorOverlay.visibility = View.VISIBLE
                    val desc = error?.description?.toString().orEmpty()
                    if (desc.isNotBlank()) {
                        binding.tvErrorDetail.text = "通信エラー ($desc)\nネットワークを確認して再読み込みしてください"
                    }
                }
            }
        }

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressBar.progress = newProgress
                if (newProgress >= 100) {
                    binding.progressBar.visibility = View.GONE
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                val allowed = origin != null && origin.contains(WEB_APP_HOST, ignoreCase = true)
                callback?.invoke(origin, allowed, false)
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    private fun refreshWidgetsAndLocation(showToast: Boolean) {
        if (isRefreshingWidget) return
        isRefreshingWidget = true
        pushStateToWeb()
        ZokeiBusWidgetProvider.updateAllWidgets(this, isRefreshing = true)

        uiScope.launch {
            if (WidgetRepository.getDisplayMode(this@MainActivity) == WidgetDisplayMode.AUTO_LOCATION_TWO_BUSES) {
                LocationDirectionResolver.resolveAndSave(this@MainActivity)
            }
            val result = WidgetRepository.fetchAndCache(this@MainActivity)
            ZokeiBusWidgetProvider.updateAllWidgets(this@MainActivity, isRefreshing = false)
            isRefreshingWidget = false
            pushStateToWeb()

            if (showToast) {
                val msg = if (result.isSuccess) "ウィジェットを最新情報に更新しました" else "更新に失敗しました"
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun pinHomeScreenWidget() {
        val appWidgetManager = AppWidgetManager.getInstance(this)
        if (appWidgetManager.isRequestPinAppWidgetSupported) {
            val provider = ComponentName(this, ZokeiBusWidgetProvider::class.java)
            val requested = appWidgetManager.requestPinAppWidget(provider, null, null)
            if (!requested) {
                Toast.makeText(
                    this,
                    "ホーム画面を長押しして「造形大バス」ウィジェットを追加してください",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            Toast.makeText(
                this,
                "ホーム画面を長押しして「造形大バス」ウィジェットを追加してください",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun checkForAppUpdates(userInitiated: Boolean) {
        updateStatus = "checking"
        updateMessage = "最新バージョンを確認中..."
        pushStateToWeb()

        uiScope.launch {
            val result = AppUpdater.checkLatestRelease()
            result.onSuccess { release ->
                if (release.hasUpdate) {
                    latestAvailableRelease = release
                    updateStatus = "available"
                    updateMessage = "新しいバージョン ${release.tagName} が利用可能です"
                    binding.barUpdateAvailable.visibility = View.VISIBLE
                    binding.tvTopUpdateMessage.text =
                        "新しいアプリ版 ${release.tagName} が利用可能です"
                    binding.btnTopUpdateAction.text = "今すぐ更新"
                    binding.btnTopUpdateAction.isEnabled = true
                } else {
                    latestAvailableRelease = null
                    updateStatus = "up_to_date"
                    updateMessage = "最新バージョン（v${BuildConfig.VERSION_NAME}）を利用中です"
                    binding.barUpdateAvailable.visibility = View.GONE
                    if (userInitiated) {
                        Toast.makeText(this@MainActivity, "すでに最新バージョンです", Toast.LENGTH_SHORT).show()
                    }
                }
            }.onFailure { err ->
                updateStatus = "error"
                updateMessage = "確認に失敗しました: ${err.localizedMessage ?: "通信エラー"}"
                if (userInitiated) {
                    Toast.makeText(this@MainActivity, "アップデート確認に失敗しました", Toast.LENGTH_SHORT).show()
                }
            }
            pushStateToWeb()
        }
    }

    private fun downloadAndInstallUpdate(release: ReleaseInfo) {
        if (isDownloadingUpdate) return
        isDownloadingUpdate = true
        updateStatus = "downloading"
        downloadProgress = 0
        updateMessage = "APK をダウンロード中..."

        binding.barUpdateAvailable.visibility = View.VISIBLE
        binding.btnTopUpdateAction.isEnabled = false
        binding.btnTopUpdateAction.text = "取得中..."
        binding.progressTopUpdate.visibility = View.VISIBLE
        binding.progressTopUpdate.isIndeterminate = release.apkSizeBytes <= 0L
        binding.progressTopUpdate.progress = 0
        pushStateToWeb()

        uiScope.launch {
            val result = AppUpdater.downloadApk(this@MainActivity, release) { downloaded, total ->
                withContext(Dispatchers.Main) {
                    if (total > 0L) {
                        val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                        downloadProgress = percent
                        val dlMb = downloaded / (1024.0 * 1024.0)
                        val totalMb = total / (1024.0 * 1024.0)
                        updateMessage = String.format("ダウンロード中... %d%% (%.1f / %.1f MB)", percent, dlMb, totalMb)
                        binding.progressTopUpdate.isIndeterminate = false
                        binding.progressTopUpdate.progress = percent
                        binding.tvTopUpdateMessage.text = updateMessage
                    } else {
                        val dlMb = downloaded / (1024.0 * 1024.0)
                        updateMessage = String.format("ダウンロード中... %.1f MB", dlMb)
                        binding.tvTopUpdateMessage.text = updateMessage
                    }
                    pushStateToWeb()
                }
            }

            isDownloadingUpdate = false
            binding.progressTopUpdate.visibility = View.GONE
            binding.btnTopUpdateAction.isEnabled = true

            result.onSuccess { apkFile ->
                updateStatus = "available"
                downloadProgress = 100
                updateMessage = "ダウンロード完了！更新画面を開きます..."
                binding.tvTopUpdateMessage.text = "ダウンロード完了（${release.tagName}）"
                binding.btnTopUpdateAction.text = "インストール"
                pushStateToWeb()
                startInstallWithPermissionCheck(apkFile)
            }.onFailure { err ->
                updateStatus = "available"
                downloadProgress = -1
                updateMessage = "ダウンロード失敗: ${err.localizedMessage ?: "通信エラー"}"
                binding.tvTopUpdateMessage.text = "ダウンロードに失敗しました"
                binding.btnTopUpdateAction.text = "再試行"
                pushStateToWeb()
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

    private fun openExternalUrl(uri: Uri) {
        try {
            val toolbarColor = ContextCompat.getColor(this, R.color.teal_primary)
            val colorParams = CustomTabColorSchemeParams.Builder()
                .setToolbarColor(toolbarColor)
                .build()
            CustomTabsIntent.Builder()
                .setDefaultColorSchemeParams(colorParams)
                .setShowTitle(true)
                .build()
                .launchUrl(this, uri)
        } catch (_: Exception) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        }
    }

    private fun buildStateJson(): String {
        val hasFg = LocationDirectionResolver.hasLocationPermission(this)
        val hasBg = LocationDirectionResolver.hasBackgroundLocationPermission(this)
        val resolution = WidgetRepository.getLastLocationResolution(this)
        val manual = WidgetRepository.getManualDirectionOverride(this)
        val effectiveDir = manual ?: resolution.direction

        val locationText = if (!hasFg) {
            "位置情報未許可（許可すると大学/駅に合わせて自動切替します）"
        } else {
            val distText = resolution.distanceToUnivMeters?.let { distM ->
                if (distM >= 1000) String.format("大学まで約 %.1fkm", distM / 1000.0)
                else "大学まで約 ${distM}m"
            } ?: "位置取得待ち"
            val overrideNote = if (manual != null) "・手動反転中" else ""
            "📍 ${resolution.areaLabel}（$distText）→「${effectiveDir.label}」$overrideNote"
        }

        val allLinesArr = JSONArray()
        RailwayCatalog.ALL_OPTIONS.forEach { opt ->
            allLinesArr.put(
                JSONObject().apply {
                    put("id", opt.id)
                    put("name", opt.name)
                    put("shortName", opt.shortName)
                    put("colorHex", opt.colorHex)
                }
            )
        }

        val syncWithPwa = WidgetRepository.isSyncLinesWithPwa(this)
        val effectiveLineIds = WidgetRepository.getSelectedLineIds(this)
        val manualLineIds = WidgetRepository.getManualLineIds(this)
        val cachedRailwaysById = WidgetRepository.getCachedSummary(this)?.railways?.associateBy { it.id }.orEmpty()
        val catalogById = RailwayCatalog.FULL_CATALOG_BY_ID

        val effectiveLinesDetailed = JSONArray()
        effectiveLineIds.forEach { id ->
            val cached = cachedRailwaysById[id]
            val cat = catalogById[id]
            effectiveLinesDetailed.put(
                JSONObject().apply {
                    put("id", id)
                    put("shortName", cached?.shortName ?: cat?.shortName ?: id)
                    put("colorHex", cached?.color ?: cat?.colorHex ?: "#0B5D69")
                }
            )
        }

        val manualLinesArr = JSONArray()
        manualLineIds.forEach { manualLinesArr.put(it) }

        val canPin = AppWidgetManager.getInstance(this).isRequestPinAppWidgetSupported

        return JSONObject().apply {
            put("displayMode", WidgetRepository.getDisplayMode(this@MainActivity).prefValue)
            put("trainTransferDirection", WidgetRepository.getTrainTransferDirection(this@MainActivity).prefValue)
            put("transferMinutes", WidgetRepository.getTransferMinutes(this@MainActivity))
            put("syncLinesWithPwa", syncWithPwa)
            put("effectiveLines", effectiveLinesDetailed)
            put("manualSelectedLines", manualLinesArr)
            put("allLines", allLinesArr)
            put("hasLocationPermission", hasFg)
            put("needsBackgroundPrompt", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasFg && !hasBg)
            put("locationStatusText", locationText)
            put("canPinWidget", canPin)
            put("isRefreshingWidget", isRefreshingWidget)
            put("appVersion", BuildConfig.VERSION_NAME)
            put("updateStatus", updateStatus)
            put("updateTag", latestAvailableRelease?.tagName ?: "")
            put("updateMessage", updateMessage)
            put("downloadProgress", downloadProgress)
        }.toString()
    }

    private fun pushStateToWeb() {
        runOnUiThread {
            binding.webView.evaluateJavascript(
                "window.__zokeiSyncAndroidSettings && window.__zokeiSyncAndroidSettings();",
                null
            )
        }
    }

    /**
     * 1) Hooks localStorage (`zokei_bus_notifications.selectedTrainLines`) so any railway selection
     *    made in the PWA automatically syncs to the Android home screen widget in real time.
     * 2) Seamlessly embeds native-styled Android Widget & App Update settings inside the PWA's
     *    Settings tab using the exact same light/dark visual design tokens.
     */
    private fun injectAndroidSettingsIntegration(webView: WebView?) {
        webView ?: return
        val script = """
            (function() {
              if (!window.ZokeiAndroidBridge) return;
              var WRAPPER_ID = 'zokei-android-inline-settings';
              var PWA_PREFS_KEY = 'zokei_bus_notifications';
              var scheduled = false;

              function syncPwaLinesFromStorage() {
                try {
                  var DEFAULT_PWA_LINES = ['yokohama', 'chuo-rapid', 'keio-sagamihara'];
                  var raw = localStorage.getItem(PWA_PREFS_KEY);
                  if (!raw) {
                    window.ZokeiAndroidBridge.syncPwaSelectedLines(JSON.stringify(DEFAULT_PWA_LINES));
                    return;
                  }
                  var parsed = JSON.parse(raw);
                  var isCustomized = !!(parsed && parsed.hasCustomizedLines);
                  var schemaVer = (parsed && parsed.schemaVersion) || 0;
                  var rawLines = parsed && Array.isArray(parsed.selectedTrainLines) ? parsed.selectedTrainLines : [];
                  var effectiveLines = (rawLines.length > 0 && isCustomized && (schemaVer >= 7 || rawLines.length < 40))
                    ? rawLines
                    : DEFAULT_PWA_LINES;
                  window.ZokeiAndroidBridge.syncPwaSelectedLines(JSON.stringify(effectiveLines));
                  if (parsed && typeof parsed.transferMinutes === 'number') {
                    window.ZokeiAndroidBridge.syncPwaTransferMinutes(Math.round(parsed.transferMinutes));
                  }
                } catch (e) {}
              }

              // Hook Storage.prototype.setItem once so PWA railway changes immediately sync to widget
              if (!window.__zokeiStorageHooked) {
                window.__zokeiStorageHooked = true;
                try {
                  var origSetItem = Storage.prototype.setItem;
                  Storage.prototype.setItem = function(k, v) {
                    origSetItem.apply(this, arguments);
                    if (k === PWA_PREFS_KEY) {
                      setTimeout(syncPwaLinesFromStorage, 0);
                    }
                  };
                } catch (e) {}
              }
              syncPwaLinesFromStorage();

              function notifyTheme() {
                try {
                  var isDark = document.documentElement.classList.contains('dark');
                  window.ZokeiAndroidBridge.onWebThemeChanged(isDark);
                } catch (e) {}
              }

              function esc(s) {
                return String(s || '')
                  .replace(/&/g, '&amp;')
                  .replace(/</g, '&lt;')
                  .replace(/>/g, '&gt;')
                  .replace(/"/g, '&quot;');
              }

              function renderCard(card) {
                var state = null;
                try { state = JSON.parse(window.ZokeiAndroidBridge.getStateJson()); } catch (e) { return; }
                if (!state) return;

                var isDark = document.documentElement.classList.contains('dark');
                var isAuto = state.displayMode === 'auto_location_two_buses';
                var trainDir = state.trainTransferDirection || 'hachioji';
                var transferMin = (typeof state.transferMinutes === 'number') ? state.transferMinutes : 3;
                var syncWithPwa = !!state.syncLinesWithPwa;
                var manualSet = {};
                (state.manualSelectedLines || []).forEach(function(id) { manualSet[id] = true; });

                var surface = isDark ? '#171A1D' : '#FFFFFF';
                var innerBg = isDark ? '#1C2024' : '#FAF9F5';
                var border = isDark ? '#282D33' : '#E4E2DA';
                var divider = isDark ? '#22272D' : '#EFECE4';
                var textPrimary = isDark ? '#F2F1EC' : '#111315';
                var textMuted = isDark ? '#8E96A0' : '#6E7680';
                var teal = isDark ? '#4CC4BE' : '#0B5D69';
                var activeBg = isDark ? '#F2F1EC' : '#111315';
                var activeText = isDark ? '#111315' : '#FFFFFF';

                card.style.marginTop = '16px';
                card.style.marginBottom = '16px';
                card.style.borderRadius = '16px';
                card.style.border = '1px solid ' + border;
                card.style.background = surface;
                card.style.overflow = 'hidden';
                card.style.fontFamily = 'inherit';

                function modeBtnStyle(active) {
                  return 'min-height:54px;padding:10px 14px;border-radius:12px;text-align:left;cursor:pointer;transition:opacity 0.15s;' +
                    'border:1px solid ' + (active ? activeBg : border) + ';' +
                    'background:' + (active ? activeBg : innerBg) + ';' +
                    'color:' + (active ? activeText : textPrimary) + ';';
                }

                var railwaySectionHtml = '';
                if (syncWithPwa) {
                  var allSynced = state.effectiveLines || [];
                  var maxPreviewChips = 6;
                  var visibleSynced = allSynced.slice(0, maxPreviewChips);
                  var extraCount = allSynced.length - visibleSynced.length;
                  var syncedChips = visibleSynced.map(function(item) {
                    return '<span style="display:inline-flex;align-items:center;gap:6px;padding:5px 10px;border-radius:999px;font-size:12px;font-weight:700;background:' + surface + ';color:' + textPrimary + ';border:1px solid ' + border + ';">' +
                      '<span style="width:8px;height:8px;border-radius:999px;background:' + esc(item.colorHex) + ';flex-shrink:0;"></span>' +
                      '<span>' + esc(item.shortName) + '</span>' +
                    '</span>';
                  }).join('');
                  if (extraCount > 0) {
                    syncedChips += '<span style="display:inline-flex;align-items:center;padding:5px 10px;border-radius:999px;font-size:12px;font-weight:700;background:' + surface + ';color:' + textMuted + ';border:1px solid ' + border + ';">他 ' + extraCount + ' 路線</span>';
                  }

                  railwaySectionHtml =
                    '<div style="margin-top:14px;padding:12px;border-radius:12px;background:' + innerBg + ';border:1px solid ' + border + ';">' +
                      '<div style="display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap;">' +
                        '<div style="font-size:12px;font-weight:700;color:' + textPrimary + ';">表示路線：Webアプリ設定と自動連動</div>' +
                        '<button type="button" data-act="set-sync-manual" style="padding:4px 9px;border-radius:8px;border:1px solid ' + border + ';background:' + surface + ';color:' + textMuted + ';font-size:11px;font-weight:700;cursor:pointer;">別路線を手動指定</button>' +
                      '</div>' +
                      '<div style="font-size:11px;color:' + textMuted + ';margin-top:4px;">Webアプリ側の「路線設定」を変更すると自動でウィジェットにも反映されます。</div>' +
                      '<div style="display:flex;flex-wrap:wrap;gap:6px;margin-top:8px;">' + syncedChips + '</div>' +
                    '</div>';
                } else {
                  var linesHtml = (state.allLines || []).map(function(opt) {
                    var active = !!manualSet[opt.id];
                    return '<button type="button" data-line-id="' + esc(opt.id) + '" style="' +
                      'display:inline-flex;align-items:center;gap:6px;padding:7px 11px;border-radius:999px;font-size:12px;font-weight:700;cursor:pointer;' +
                      'border:1px solid ' + (active ? activeBg : border) + ';' +
                      'background:' + (active ? activeBg : innerBg) + ';' +
                      'color:' + (active ? activeText : textPrimary) + ';">' +
                      '<span style="width:8px;height:8px;border-radius:999px;background:' + esc(opt.colorHex) + ';flex-shrink:0;"></span>' +
                      '<span>' + esc(opt.shortName) + '</span>' +
                      '</button>';
                  }).join('');

                  railwaySectionHtml =
                    '<div style="margin-top:14px;">' +
                      '<div style="display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:8px;">' +
                        '<div style="font-size:12px;font-weight:700;color:' + textPrimary + ';">ウィジェットに表示する路線（手動指定）</div>' +
                        '<button type="button" data-act="set-sync-pwa" style="padding:4px 9px;border-radius:8px;border:1px solid ' + border + ';background:' + innerBg + ';color:' + teal + ';font-size:11px;font-weight:700;cursor:pointer;">Webアプリと連動に戻す</button>' +
                      '</div>' +
                      '<div style="display:flex;flex-wrap:wrap;gap:6px;">' + linesHtml + '</div>' +
                    '</div>';
                }

                var locBtnHtml = '';
                if (!state.hasLocationPermission) {
                  locBtnHtml = '<button type="button" data-act="req-loc" style="margin-top:8px;padding:7px 12px;border-radius:9px;border:none;background:' + teal + ';color:' + (isDark ? '#0E1012' : '#FFFFFF') + ';font-size:12px;font-weight:700;cursor:pointer;">位置情報を許可する</button>';
                } else if (state.needsBackgroundPrompt) {
                  locBtnHtml = '<button type="button" data-act="req-bg-loc" style="margin-top:8px;padding:6px 11px;border-radius:9px;border:1px solid ' + border + ';background:' + surface + ';color:' + teal + ';font-size:11px;font-weight:700;cursor:pointer;">自動更新用に「常に許可」を設定</button>';
                }

                var pinBtnHtml = state.canPinWidget
                  ? '<button type="button" data-act="pin-widget" style="padding:9px 14px;border-radius:10px;border:1px solid ' + border + ';background:' + innerBg + ';color:' + textPrimary + ';font-size:12px;font-weight:700;cursor:pointer;">ホーム画面に追加</button>'
                  : '';

                var updateActionBtn = '';
                if (state.updateStatus === 'downloading') {
                  updateActionBtn = '<button type="button" disabled style="padding:9px 14px;border-radius:10px;border:none;background:' + teal + ';opacity:0.65;color:' + (isDark ? '#0E1012' : '#FFFFFF') + ';font-size:12px;font-weight:700;">ダウンロード中...</button>';
                } else if (state.updateStatus === 'available' && state.updateTag) {
                  updateActionBtn = '<button type="button" data-act="download-update" style="padding:9px 14px;border-radius:10px;border:none;background:' + teal + ';color:' + (isDark ? '#0E1012' : '#FFFFFF') + ';font-size:12px;font-weight:700;cursor:pointer;">' + esc(state.updateTag) + ' をダウンロードして更新</button>';
                } else {
                  updateActionBtn = '<button type="button" data-act="check-update" style="padding:9px 14px;border-radius:10px;border:1px solid ' + border + ';background:' + innerBg + ';color:' + textPrimary + ';font-size:12px;font-weight:700;cursor:pointer;">アップデートを確認</button>';
                }

                var progressHtml = (state.updateStatus === 'downloading')
                  ? '<div style="margin-top:8px;height:5px;border-radius:999px;background:' + divider + ';overflow:hidden;">' +
                      '<div style="height:100%;width:' + Math.max(8, state.downloadProgress || 15) + '%;background:' + teal + ';transition:width 0.15s;"></div>' +
                    '</div>'
                  : '';

                var verBadgeBg = (state.updateStatus === 'available') ? '#EF4444' : innerBg;
                var verBadgeColor = (state.updateStatus === 'available') ? '#FFFFFF' : textMuted;
                var verBadgeText = (state.updateStatus === 'available' && state.updateTag)
                  ? ('新着 ' + state.updateTag)
                  : ('v' + state.appVersion);

                card.innerHTML =
                  '<section style="padding:20px;">' +
                    '<div style="display:flex;align-items:center;justify-content:space-between;gap:8px;">' +
                      '<div style="display:flex;align-items:center;gap:8px;">' +
                        '<svg width="16" height="16" viewBox="0 0 24 24" fill="' + teal + '"><path d="M3 13h8V3H3v10zm0 8h8v-6H3v6zm10 0h8V11h-8v10zm0-18v6h8V3h-8z"/></svg>' +
                        '<h3 style="margin:0;font-size:16px;font-weight:700;color:' + textPrimary + ';">ホーム画面ウィジェット</h3>' +
                      '</div>' +
                      '<span style="font-size:11px;font-weight:700;padding:2px 8px;border-radius:999px;background:' + innerBg + ';color:' + teal + ';border:1px solid ' + border + ';">Android</span>' +
                    '</div>' +
                    '<p style="margin:6px 0 0;font-size:12px;color:' + textMuted + ';line-height:1.5;">現在地に応じた方面の自動切替や、ウィジェットの動作を設定できます。</p>' +

                    '<div style="display:grid;grid-template-columns:1fr 1fr;gap:8px;margin-top:12px;">' +
                      '<button type="button" data-mode="auto_location_two_buses" style="' + modeBtnStyle(isAuto) + '">' +
                        '<div style="font-size:13px;font-weight:700;">現在地で自動切替</div>' +
                        '<div style="font-size:11px;opacity:0.75;margin-top:2px;">発車順に2便を大きく表示</div>' +
                      '</button>' +
                      '<button type="button" data-mode="both_directions" style="' + modeBtnStyle(!isAuto) + '">' +
                        '<div style="font-size:13px;font-weight:700;">両方面を並べて表示</div>' +
                        '<div style="font-size:11px;opacity:0.75;margin-top:2px;">駅→大学 / 大学→駅</div>' +
                      '</button>' +
                    '</div>' +

                    (isAuto ? (
                      '<div style="margin-top:10px;padding:10px 12px;border-radius:12px;background:' + innerBg + ';border:1px solid ' + border + ';">' +
                        '<div style="font-size:12px;color:' + textPrimary + ';line-height:1.45;">' + esc(state.locationStatusText) + '</div>' +
                        locBtnHtml +
                      '</div>'
                    ) : '') +

                    '<div style="margin-top:14px;">' +
                      '<div style="font-size:12px;font-weight:700;color:' + textPrimary + ';">乗継電車の表示方面（JR横浜線・相原駅）</div>' +
                      '<div style="font-size:11px;color:' + textMuted + ';margin-top:2px;">ウィジェットの各バス便に乗り継げる電車時刻を表示します（乗換時間 ' + transferMin + '分・Web設定連動）</div>' +
                      '<div style="display:grid;grid-template-columns:1fr 1fr 1fr;gap:6px;margin-top:8px;">' +
                        '<button type="button" data-train-dir="hachioji" style="' + modeBtnStyle(trainDir === 'hachioji') + ';min-height:46px;padding:8px 10px;">' +
                          '<div style="font-size:12px;font-weight:700;">八王子方面</div>' +
                          '<div style="font-size:10px;opacity:0.75;">2番線</div>' +
                        '</button>' +
                        '<button type="button" data-train-dir="yokohama" style="' + modeBtnStyle(trainDir === 'yokohama') + ';min-height:46px;padding:8px 10px;">' +
                          '<div style="font-size:12px;font-weight:700;">横浜方面</div>' +
                          '<div style="font-size:10px;opacity:0.75;">1番線</div>' +
                        '</button>' +
                        '<button type="button" data-train-dir="none" style="' + modeBtnStyle(trainDir === 'none') + ';min-height:46px;padding:8px 10px;">' +
                          '<div style="font-size:12px;font-weight:700;">表示しない</div>' +
                          '<div style="font-size:10px;opacity:0.75;">バスのみ</div>' +
                        '</button>' +
                      '</div>' +
                    '</div>' +

                    railwaySectionHtml +

                    '<div style="display:flex;flex-wrap:wrap;gap:8px;margin-top:14px;">' +
                      '<button type="button" data-act="refresh-widget" style="padding:9px 14px;border-radius:10px;border:none;background:' + teal + ';color:' + (isDark ? '#0E1012' : '#FFFFFF') + ';font-size:12px;font-weight:700;cursor:pointer;">' +
                        (state.isRefreshingWidget ? '更新中...' : 'ウィジェットを今すぐ更新') +
                      '</button>' +
                      pinBtnHtml +
                    '</div>' +
                  '</section>' +

                  '<section style="padding:20px;border-top:1px solid ' + divider + ';">' +
                    '<div style="display:flex;align-items:center;justify-content:space-between;gap:8px;">' +
                      '<h3 style="margin:0;font-size:15px;font-weight:700;color:' + textPrimary + ';">Android アプリのアップデート</h3>' +
                      '<span style="font-size:11px;font-weight:700;padding:2px 9px;border-radius:999px;background:' + verBadgeBg + ';color:' + verBadgeColor + ';border:1px solid ' + border + ';">' + esc(verBadgeText) + '</span>' +
                    '</div>' +
                    '<p style="margin:6px 0 0;font-size:12px;color:' + textMuted + ';line-height:1.5;">' + esc(state.updateMessage) + '</p>' +
                    progressHtml +
                    '<div style="display:flex;flex-wrap:wrap;gap:8px;margin-top:12px;">' +
                      updateActionBtn +
                      '<button type="button" data-act="open-releases" style="padding:9px 12px;border-radius:10px;border:1px solid ' + border + ';background:' + innerBg + ';color:' + textMuted + ';font-size:12px;font-weight:700;cursor:pointer;">Releases</button>' +
                    '</div>' +
                  '</section>';
              }

              function bindDelegatedClicks(card) {
                if (card.__zokeiBound) return;
                card.__zokeiBound = true;
                card.addEventListener('click', function(ev) {
                  var btn = ev.target && ev.target.closest ? ev.target.closest('button') : null;
                  if (!btn) return;
                  var mode = btn.getAttribute('data-mode');
                  if (mode) {
                    window.ZokeiAndroidBridge.setDisplayMode(mode);
                    return;
                  }
                  var trainDirAttr = btn.getAttribute('data-train-dir');
                  if (trainDirAttr) {
                    window.ZokeiAndroidBridge.setTrainTransferDirection(trainDirAttr);
                    return;
                  }
                  var lineId = btn.getAttribute('data-line-id');
                  if (lineId) {
                    window.ZokeiAndroidBridge.toggleLine(lineId);
                    return;
                  }
                  var act = btn.getAttribute('data-act');
                  if (act === 'req-loc') window.ZokeiAndroidBridge.requestLocationPermission();
                  else if (act === 'req-bg-loc') window.ZokeiAndroidBridge.requestBackgroundLocationPermission();
                  else if (act === 'set-sync-pwa') {
                    syncPwaLinesFromStorage();
                    window.ZokeiAndroidBridge.setSyncLinesWithPwa(true);
                  } else if (act === 'set-sync-manual') {
                    window.ZokeiAndroidBridge.setSyncLinesWithPwa(false);
                  } else if (act === 'refresh-widget') window.ZokeiAndroidBridge.refreshWidgetsNow();
                  else if (act === 'pin-widget') window.ZokeiAndroidBridge.pinWidget();
                  else if (act === 'check-update') window.ZokeiAndroidBridge.checkForUpdates();
                  else if (act === 'download-update') window.ZokeiAndroidBridge.downloadAndInstallUpdate();
                  else if (act === 'open-releases') window.ZokeiAndroidBridge.openReleasesPage();
                });
              }

              function syncSettingsCard() {
                scheduled = false;
                notifyTheme();

                var h3s = document.querySelectorAll('h3');
                var anchorHeading = null;
                for (var i = 0; i < h3s.length; i++) {
                  var txt = (h3s[i].textContent || '').trim();
                  if (txt.indexOf('フォント') !== -1) {
                    anchorHeading = h3s[i];
                    break;
                  }
                }
                if (!anchorHeading) {
                  for (var j = 0; j < h3s.length; j++) {
                    if ((h3s[j].textContent || '').trim() === '外観テーマ') {
                      anchorHeading = h3s[j];
                      break;
                    }
                  }
                }

                var existing = document.getElementById(WRAPPER_ID);
                if (!anchorHeading) {
                  if (existing && existing.parentNode) existing.parentNode.removeChild(existing);
                  return;
                }

                var sectionEl = anchorHeading.closest('section');
                var outerCard = sectionEl && sectionEl.parentElement;
                var pageContainer = outerCard && outerCard.parentElement;
                if (!pageContainer) return;

                if (!existing) {
                  existing = document.createElement('div');
                  existing.id = WRAPPER_ID;
                  bindDelegatedClicks(existing);
                  outerCard.insertAdjacentElement('afterend', existing);
                } else if (existing.previousElementSibling !== outerCard) {
                  outerCard.insertAdjacentElement('afterend', existing);
                }
                renderCard(existing);
              }

              function scheduleSync() {
                if (scheduled) return;
                scheduled = true;
                requestAnimationFrame(syncSettingsCard);
              }

              window.__zokeiSyncAndroidSettings = scheduleSync;

              if (!window.__zokeiAndroidObserverAttached) {
                window.__zokeiAndroidObserverAttached = true;
                var obs = new MutationObserver(scheduleSync);
                obs.observe(document.documentElement, {
                  childList: true,
                  subtree: true,
                  attributes: true,
                  attributeFilter: ['class']
                });
              }
              scheduleSync();
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private inner class ZokeiAndroidBridge {
        @JavascriptInterface
        fun getStateJson(): String = buildStateJson()

        @JavascriptInterface
        fun onWebThemeChanged(isDark: Boolean) {
            runOnUiThread { syncSystemBarsWithWebTheme(isDark) }
        }

        @JavascriptInterface
        fun syncPwaSelectedLines(jsonArrayStr: String) {
            runOnUiThread {
                val ids = runCatching {
                    val arr = JSONArray(jsonArrayStr)
                    buildList {
                        for (i in 0 until arr.length()) {
                            val item = arr.optString(i, "").trim()
                            if (item.isNotEmpty()) add(item)
                        }
                    }
                }.getOrDefault(emptyList())

                if (ids.isEmpty()) return@runOnUiThread
                val changed = WidgetRepository.savePwaSyncedLineIds(this@MainActivity, ids)
                if (changed && WidgetRepository.isSyncLinesWithPwa(this@MainActivity)) {
                    refreshWidgetsAndLocation(showToast = false)
                } else {
                    pushStateToWeb()
                }
            }
        }

        @JavascriptInterface
        fun setSyncLinesWithPwa(enabled: Boolean) {
            runOnUiThread {
                WidgetRepository.setSyncLinesWithPwa(this@MainActivity, enabled)
                refreshWidgetsAndLocation(showToast = false)
            }
        }

        @JavascriptInterface
        fun setDisplayMode(modePref: String) {
            runOnUiThread {
                val mode = WidgetDisplayMode.fromPref(modePref)
                WidgetRepository.setDisplayMode(this@MainActivity, mode)
                WidgetRepository.setManualDirectionOverride(this@MainActivity, null)
                refreshWidgetsAndLocation(showToast = false)
            }
        }

        @JavascriptInterface
        fun setTrainTransferDirection(dirPref: String) {
            runOnUiThread {
                val dir = TrainTransferDirection.fromPref(dirPref)
                WidgetRepository.setTrainTransferDirection(this@MainActivity, dir)
                ZokeiBusWidgetProvider.updateAllWidgets(this@MainActivity, isRefreshing = false)
                pushStateToWeb()
            }
        }

        @JavascriptInterface
        fun syncPwaTransferMinutes(minutes: Int) {
            runOnUiThread {
                val changed = WidgetRepository.setTransferMinutes(this@MainActivity, minutes)
                if (changed) {
                    ZokeiBusWidgetProvider.updateAllWidgets(this@MainActivity, isRefreshing = false)
                    pushStateToWeb()
                }
            }
        }

        @JavascriptInterface
        fun toggleLine(lineId: String) {
            runOnUiThread {
                val current = WidgetRepository.getManualLineIds(this@MainActivity).toMutableList()
                if (lineId in current) {
                    if (current.size <= 1) {
                        Toast.makeText(
                            this@MainActivity,
                            "少なくとも1路線を選択してください",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@runOnUiThread
                    }
                    current.remove(lineId)
                } else {
                    current.add(lineId)
                }
                WidgetRepository.setSelectedLineIds(this@MainActivity, current)
                refreshWidgetsAndLocation(showToast = false)
            }
        }

        @JavascriptInterface
        fun requestLocationPermission() {
            runOnUiThread {
                requestLocationLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        }

        @JavascriptInterface
        fun requestBackgroundLocationPermission() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        requestBackgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    } catch (_: Exception) {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null)
                        )
                        startActivity(intent)
                    }
                }
            }
        }

        @JavascriptInterface
        fun refreshWidgetsNow() {
            runOnUiThread {
                WidgetRepository.setManualDirectionOverride(this@MainActivity, null)
                refreshWidgetsAndLocation(showToast = true)
            }
        }

        @JavascriptInterface
        fun pinWidget() {
            runOnUiThread { pinHomeScreenWidget() }
        }

        @JavascriptInterface
        fun checkForUpdates() {
            runOnUiThread { checkForAppUpdates(userInitiated = true) }
        }

        @JavascriptInterface
        fun downloadAndInstallUpdate() {
            runOnUiThread {
                val release = latestAvailableRelease
                if (release != null) {
                    downloadAndInstallUpdate(release)
                } else {
                    checkForAppUpdates(userInitiated = true)
                }
            }
        }

        @JavascriptInterface
        fun openReleasesPage() {
            runOnUiThread { openExternalUrl(Uri.parse(AppUpdater.GITHUB_RELEASES_URL)) }
        }
    }

    companion object {
        private const val JS_BRIDGE_NAME = "ZokeiAndroidBridge"
        private const val WEB_APP_HOST = "zokei-timetable.vercel.app"
    }
}
