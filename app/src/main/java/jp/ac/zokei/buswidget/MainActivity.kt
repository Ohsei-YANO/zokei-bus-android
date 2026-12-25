package jp.ac.zokei.buswidget

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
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
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import jp.ac.zokei.buswidget.data.AppUpdater
import jp.ac.zokei.buswidget.data.RailwayCatalog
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

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var availableUpdateTag: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WidgetUpdateWorker.schedulePeriodic(this)

        setupControls()
        setupWebView()
        setupBackNavigation()

        if (savedInstanceState != null) {
            binding.webView.restoreState(savedInstanceState)
        } else {
            binding.webView.loadUrl(WidgetRepository.WEB_APP_URL)
        }

        checkForUpdatesQuietly()

        if (intent?.getBooleanExtra(EXTRA_OPEN_WIDGET_SETTINGS, false) == true) {
            intent.removeExtra(EXTRA_OPEN_WIDGET_SETTINGS)
            openWidgetSettings()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_WIDGET_SETTINGS, false)) {
            intent.removeExtra(EXTRA_OPEN_WIDGET_SETTINGS)
            openWidgetSettings()
        }
    }

    override fun onResume() {
        super.onResume()
        // Refresh the injected Settings tab card in case widget preferences changed
        binding.webView.evaluateJavascript(
            "window.__zokeiRefreshAndroidCard && window.__zokeiRefreshAndroidCard();",
            null
        )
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

    private fun setupControls() {
        binding.btnFloatingWidgetSettings.setOnClickListener {
            openWidgetSettings()
        }
        binding.btnErrorOpenSettings.setOnClickListener {
            openWidgetSettings()
        }
        binding.btnRetryWeb.setOnClickListener {
            binding.layoutErrorOverlay.visibility = View.GONE
            binding.webView.loadUrl(WidgetRepository.WEB_APP_URL)
        }
        binding.btnTopUpdateOpen.setOnClickListener {
            openWidgetSettings()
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
            databaseEnabled = true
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
                // Keep zokei-timetable.vercel.app inside the app; open external links in Custom Tabs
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

    private fun openWidgetSettings() {
        startActivity(Intent(this, WidgetSettingsActivity::class.java))
    }

    private fun pinHomeScreenWidget() {
        val appWidgetManager = AppWidgetManager.getInstance(this)
        if (appWidgetManager.isRequestPinAppWidgetSupported) {
            val provider = ComponentName(this, ZokeiBusWidgetProvider::class.java)
            val requested = appWidgetManager.requestPinAppWidget(provider, null, null)
            if (!requested) {
                Toast.makeText(
                    this,
                    "ホーム画面を長押ししてウィジェットを追加してください",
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

    private fun checkForUpdatesQuietly() {
        uiScope.launch {
            val result = AppUpdater.checkLatestRelease()
            result.onSuccess { release ->
                if (release.hasUpdate) {
                    availableUpdateTag = release.tagName
                    binding.dotUpdateBadge.visibility = View.VISIBLE
                    binding.barUpdateAvailable.visibility = View.VISIBLE
                    binding.tvTopUpdateMessage.text =
                        "新しいアプリ版 ${release.tagName} が利用可能です"
                    binding.webView.evaluateJavascript(
                        "window.__zokeiRefreshAndroidCard && window.__zokeiRefreshAndroidCard();",
                        null
                    )
                }
            }
        }
    }

    private fun buildWidgetSummaryForWeb(): String {
        val modeLabel = when (WidgetRepository.getDisplayMode(this)) {
            WidgetDisplayMode.AUTO_LOCATION_TWO_BUSES -> {
                val res = WidgetRepository.getLastLocationResolution(this)
                if (res.usedLocation) "現在地自動切替（${res.areaLabel}・2便）" else "現在地自動切替（2便）"
            }
            WidgetDisplayMode.BOTH_DIRECTIONS -> "両方面表示"
        }
        val selectedIds = WidgetRepository.getSelectedLineIds(this)
        val lineNames = selectedIds.mapNotNull { id ->
            RailwayCatalog.ALL_OPTIONS.firstOrNull { it.id == id }?.shortName
        }
        val linesSummary = when {
            lineNames.isEmpty() -> "横浜線"
            lineNames.size <= 2 -> lineNames.joinToString("・")
            else -> "${lineNames.take(2).joinToString("・")} 他${lineNames.size - 2}路線"
        }
        return "$modeLabel / $linesSummary"
    }

    /**
     * Injects a native-matching "Android ウィジェット・アプリ設定" card at the top of the
     * web app's own Settings tab (detected by the "外観テーマ" heading) without modifying
     * React's own DOM nodes. Also refreshes automatically on theme toggle or tab change.
     */
    private fun injectAndroidSettingsIntegration(webView: WebView?) {
        webView ?: return
        val script = """
            (function() {
              if (!window.ZokeiAndroidBridge) return;
              var CARD_ID = 'zokei-android-widget-settings-card';
              var scheduled = false;

              function styleCard(card) {
                var isDark = document.documentElement.classList.contains('dark');
                card.style.marginBottom = '16px';
                card.style.padding = '18px';
                card.style.borderRadius = '16px';
                card.style.border = isDark ? '1px solid rgba(76, 196, 190, 0.35)' : '1px solid rgba(11, 93, 105, 0.25)';
                card.style.background = isDark ? '#161B1F' : '#FFFFFF';
                card.style.boxShadow = isDark ? '0 2px 10px rgba(0,0,0,0.28)' : '0 2px 10px rgba(11,93,105,0.06)';
                card.style.fontFamily = 'inherit';

                var title = card.querySelector('[data-role="title"]');
                var summary = card.querySelector('[data-role="summary"]');
                var ver = card.querySelector('[data-role="ver"]');
                var btnSec = card.querySelector('[data-role="btn-pin"]');
                if (title) title.style.color = isDark ? '#F2F1EC' : '#111315';
                if (summary) summary.style.color = isDark ? '#8E96A0' : '#5F6973';
                if (ver) {
                  var upd = window.ZokeiAndroidBridge.getUpdateTag();
                  if (upd) {
                    ver.textContent = '更新あり ' + upd;
                    ver.style.background = '#EF4444';
                    ver.style.color = '#FFFFFF';
                  } else {
                    ver.textContent = 'Android APK v' + window.ZokeiAndroidBridge.getAppVersion();
                    ver.style.background = isDark ? 'rgba(76, 196, 190, 0.16)' : '#E4F3F5';
                    ver.style.color = isDark ? '#67E8F9' : '#0B5D69';
                  }
                }
                if (btnSec) {
                  btnSec.style.background = isDark ? '#1E252B' : '#F2F7F8';
                  btnSec.style.color = isDark ? '#67E8F9' : '#0B5D69';
                  btnSec.style.border = isDark ? '1px solid #2A3840' : '1px solid #D3E4E7';
                }
              }

              function buildCard() {
                var card = document.createElement('div');
                card.id = CARD_ID;
                card.innerHTML =
                  '<div style="display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap;">' +
                    '<div data-role="title" style="font-size:15px;font-weight:700;">Android ウィジェット・アプリ設定</div>' +
                    '<span data-role="ver" style="font-size:11px;font-weight:700;padding:3px 9px;border-radius:999px;"></span>' +
                  '</div>' +
                  '<div data-role="summary" style="font-size:12px;margin-top:6px;line-height:1.5;"></div>' +
                  '<div style="display:flex;gap:8px;margin-top:12px;flex-wrap:wrap;">' +
                    '<button type="button" data-role="btn-open" style="flex:1;min-width:150px;padding:10px 14px;border-radius:11px;border:none;background:#0B5D69;color:#FFFFFF;font-size:13px;font-weight:700;cursor:pointer;">ウィジェット設定・更新を開く</button>' +
                    '<button type="button" data-role="btn-pin" style="padding:10px 14px;border-radius:11px;font-size:12px;font-weight:700;cursor:pointer;">ホームに追加</button>' +
                  '</div>';

                card.querySelector('[data-role="btn-open"]').addEventListener('click', function() {
                  window.ZokeiAndroidBridge.openWidgetSettings();
                });
                card.querySelector('[data-role="btn-pin"]').addEventListener('click', function() {
                  window.ZokeiAndroidBridge.pinWidget();
                });
                return card;
              }

              function updateCardContent(card) {
                var summary = card.querySelector('[data-role="summary"]');
                if (summary) {
                  summary.textContent = '現在の設定: ' + window.ZokeiAndroidBridge.getWidgetSummaryText() + '（現在地自動切替・路線・アプデを管理できます）';
                }
                styleCard(card);
              }

              function syncCard() {
                scheduled = false;
                var h3s = document.querySelectorAll('h3');
                var themeHeading = null;
                for (var i = 0; i < h3s.length; i++) {
                  if ((h3s[i].textContent || '').trim() === '外観テーマ') {
                    themeHeading = h3s[i];
                    break;
                  }
                }
                var existing = document.getElementById(CARD_ID);
                if (!themeHeading) {
                  if (existing && existing.parentNode) existing.parentNode.removeChild(existing);
                  return;
                }

                // Climb to the card container wrapping "外観テーマ"
                var sectionBox = themeHeading.closest('section') || themeHeading.parentElement.parentElement.parentElement;
                var host = sectionBox && sectionBox.parentElement;
                if (!host) return;

                if (!existing) {
                  existing = buildCard();
                  host.insertBefore(existing, sectionBox);
                } else if (existing.parentElement !== host) {
                  host.insertBefore(existing, sectionBox);
                }
                updateCardContent(existing);
              }

              function scheduleSync() {
                if (scheduled) return;
                scheduled = true;
                requestAnimationFrame(syncCard);
              }

              window.__zokeiRefreshAndroidCard = scheduleSync;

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
        fun openWidgetSettings() {
            runOnUiThread { this@MainActivity.openWidgetSettings() }
        }

        @JavascriptInterface
        fun pinWidget() {
            runOnUiThread { this@MainActivity.pinHomeScreenWidget() }
        }

        @JavascriptInterface
        fun getAppVersion(): String = BuildConfig.VERSION_NAME

        @JavascriptInterface
        fun getUpdateTag(): String = availableUpdateTag

        @JavascriptInterface
        fun getWidgetSummaryText(): String = buildWidgetSummaryForWeb()
    }

    companion object {
        const val EXTRA_OPEN_WIDGET_SETTINGS = "extra_open_widget_settings"
        private const val JS_BRIDGE_NAME = "ZokeiAndroidBridge"
        private const val WEB_APP_HOST = "zokei-timetable.vercel.app"
    }
}
