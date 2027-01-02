package com.yukiorita.halfbrowser

import android.content.Context
import com.yukiorita.halfbrowser.core.NavigationRequest
import com.yukiorita.halfbrowser.data.BookmarkRepository
import android.os.Build
import androidx.webkit.WebViewCompat
import com.yukiorita.halfbrowser.data.CredentialStore
import com.yukiorita.halfbrowser.data.DownloadEngine
import com.yukiorita.halfbrowser.data.DownloadStore
import com.yukiorita.halfbrowser.data.FaviconRepository
import com.yukiorita.halfbrowser.data.HistoryRepository
import com.yukiorita.halfbrowser.data.SettingsRepository
import com.yukiorita.halfbrowser.data.SiteFetcher
import com.yukiorita.halfbrowser.data.SitePermissionRepository
import com.yukiorita.halfbrowser.data.SiteWatchRepository
import com.yukiorita.halfbrowser.data.TrustRepository
import com.yukiorita.halfbrowser.data.VpnController
import com.yukiorita.halfbrowser.data.VpnHealthStore
import com.yukiorita.halfbrowser.data.VncStore
import com.yukiorita.halfbrowser.data.VpnStore
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow

enum class NavEvent { HOME, BROWSER, SETTINGS, DOWNLOADS, VNC }

/**
 * Process-wide object graph. Small and explicit on purpose: the app has no DI
 * framework, and every repository is lazily created once from the Application.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val bookmarks: BookmarkRepository by lazy { BookmarkRepository(appContext) }
    val settings: SettingsRepository by lazy { SettingsRepository(appContext) }
    val trust: TrustRepository by lazy { TrustRepository(appContext) }
    val credentials: CredentialStore by lazy { CredentialStore(appContext) }
    val siteWatch: SiteWatchRepository by lazy { SiteWatchRepository(appContext) }
    val sitePermissions: SitePermissionRepository by lazy { SitePermissionRepository(appContext) }
    val history: HistoryRepository by lazy { HistoryRepository(appContext) }
    val siteFetcher: SiteFetcher by lazy { SiteFetcher(trust, credentials) { effectiveUserAgent() } }
    val downloadsStore: DownloadStore by lazy { DownloadStore(appContext) }
    val downloads: DownloadEngine by lazy {
        DownloadEngine(appContext, downloadsStore, trust, credentials) { effectiveUserAgent() }
    }

    /**
     * User-Agent of the live WebView, mirrored here by the browser screen so
     * background fetchers and the download engine present the same browser
     * identity as the page itself. Empty until a WebView exists.
     */
    @Volatile
    var liveUserAgent: String = ""

    fun effectiveUserAgent(): String = liveUserAgent.ifBlank { derivedUserAgent() }

    private fun derivedUserAgent(): String {
        val major = runCatching {
            WebViewCompat.getCurrentWebViewPackage(appContext)?.versionName
                ?.substringBefore('.')
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "120"
        val model = Build.MODEL.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifBlank { "Android" }
        val release = Build.VERSION.RELEASE.ifBlank { "13" }
        return "Mozilla/5.0 (Linux; Android $release; $model) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$major.0.0.0 Mobile Safari/537.36"
    }
    val favicons: FaviconRepository by lazy {
        FaviconRepository(appContext, bookmarks, siteFetcher, settings)
    }
    val vpnStore: VpnStore by lazy { VpnStore(appContext) }
    val vncStore: VncStore by lazy { VncStore(appContext) }
    val vpnHealth: VpnHealthStore by lazy { VpnHealthStore(appContext) }
    val vpn: VpnController by lazy { VpnController(appContext, vpnStore, settings, vpnHealth) }

    private val _trustRevision = MutableStateFlow(0)
    /** Incremented when the user trusts/revokes a certificate in settings. */
    val trustRevision: StateFlow<Int> = _trustRevision.asStateFlow()

    private val _openRequest = MutableStateFlow<NavigationRequest.Open?>(null)
    val openRequest: StateFlow<NavigationRequest.Open?> = _openRequest.asStateFlow()

    // A Channel (not SharedFlow) so a navigation requested before Compose starts
    // collecting (a cold start from an external link) is buffered, not dropped.
    private val _navEvents = Channel<NavEvent>(Channel.BUFFERED)
    val navEvents: Flow<NavEvent> = _navEvents.receiveAsFlow()

    fun requestOpen(
        url: String,
        bookmarkId: String? = null,
        fromExternalApp: Boolean = false,
    ) {
        _openRequest.value = NavigationRequest.Open(url, bookmarkId, fromExternalApp)
        _navEvents.trySend(NavEvent.BROWSER)
    }

    fun notifyTrustChanged() {
        _trustRevision.value += 1
    }

    fun requestHome() {
        _navEvents.trySend(NavEvent.HOME)
    }

    fun requestSettings() {
        _navEvents.trySend(NavEvent.SETTINGS)
    }

    fun requestDownloads() {
        _navEvents.trySend(NavEvent.DOWNLOADS)
    }

    private val _vncProfileId = MutableStateFlow<String?>(null)
    val vncProfileId: StateFlow<String?> = _vncProfileId.asStateFlow()

    fun requestVnc(profileId: String) {
        _vncProfileId.value = profileId
        _navEvents.trySend(NavEvent.VNC)
    }
}
