package com.oxide.browser

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * One tab: its own GeckoSession plus the bits of UI state we need to draw the
 * chrome and to restore the tab later. All tabs share the single GeckoRuntime
 * from [OxideApplication].
 */
private class BrowserTab(
    val id: Long,
    val isPrivate: Boolean,
    val openedFromLink: Boolean,
    val openerId: Long?,
    var session: GeckoSession,
) {
    /** True while this tab shows the native home page instead of a web page. */
    var isHome: Boolean = true
    var url: String = ""
    var title: String = ""
    var sessionState: String? = null
    var canGoBack: Boolean = false
    var canGoForward: Boolean = false
    var loading: Boolean = false
    val historyTracker = HistoryVisitTracker()

    /** Last time this tab was selected; drives the automatic tab-close policy. */
    var lastUsed: Long = System.currentTimeMillis()

    /** Small thumbnail shown in the tab tray. Never written to disk for private tabs. */
    var thumbnail: Bitmap? = null

    /** Set when the tab is being closed so late captures do not bring it back. */
    @Volatile
    var closed: Boolean = false
}

/**
 * A tab switch that is waiting for its first painted frame before the
 * transition thumbnail is removed.
 */
private class PageReveal(val tab: BrowserTab) {
    var growDone: Boolean = false
    var painted: Boolean = false
    var revealing: Boolean = false
    var timeout: Runnable? = null
}

private enum class PanelState { HIDDEN, OPENING, SHOWN, CLOSING }

class MainActivity : OxideActivity() {

    private lateinit var root: View
    private lateinit var chrome: View
    private lateinit var toolbar: View
    private lateinit var content: View
    private lateinit var addressBar: EditText
    private lateinit var addressBarBox: View
    private lateinit var addressSearchEngine: ImageButton
    private lateinit var homeButton: ImageButton
    private lateinit var toolbarMenu: ImageButton
    private lateinit var toolbarSpacer: View
    private lateinit var homePage: View
    private lateinit var homeBrand: View
    private lateinit var homeSuggestions: LinearLayout
    private lateinit var homeSearchBox: View
    private lateinit var homeSearch: EditText
    private lateinit var homeSearchEngine: ImageButton
    private lateinit var progressBar: ProgressBar
    private lateinit var geckoView: GeckoView
    private lateinit var tabCountButton: TextView
    private lateinit var privateBanner: TextView
    private lateinit var tabPanel: View
    private lateinit var segmentPrivate: View
    private lateinit var segmentNormal: View
    private lateinit var segmentPrivateIcon: ImageView
    private lateinit var segmentNormalLabel: TextView
    private lateinit var segmentIndicator: View
    private lateinit var tabGrid: RecyclerView
    private lateinit var tabEmpty: TextView
    private lateinit var tabAdapter: TabAdapter
    private lateinit var transitionLayer: View
    private lateinit var transitionImage: ImageView
    private lateinit var findBar: View
    private lateinit var findInput: EditText
    private lateinit var findCount: TextView
    private lateinit var findPrevious: ImageButton
    private lateinit var findNext: ImageButton

    private val runtime: GeckoRuntime
        get() = (application as OxideApplication).runtime
    private val history: HistoryStore
        get() = (application as OxideApplication).history
    private val bookmarks: BookmarkStore
        get() = (application as OxideApplication).bookmarks
    private val extensions: ExtensionManager
        get() = (application as OxideApplication).extensions
    private val downloadController: DownloadController
        get() = (application as OxideApplication).downloadController
    private val sitePermissions: SitePermissionStore
        get() = (application as OxideApplication).sitePermissions
    private lateinit var prefs: SharedPreferences
    private lateinit var settings: SettingsStore
    private var browserMenu: BrowserMenu? = null
    private var contextMenu: ContextMenu? = null
    private var contextWebExecutor: GeckoWebExecutor? = null
    private var searchEngineMenu: SearchEngineMenu? = null
    private var appliedTrackingProtection: TrackingProtection? = null
    private var extensionActiveSession: GeckoSession? = null

    private class SystemPermissionRequest(
        val permissions: Array<String>,
        val onResult: (Boolean) -> Unit,
    )

    private val pendingSystemPermissions = ArrayDeque<SystemPermissionRequest>()
    private var activeSystemPermission: SystemPermissionRequest? = null
    private val pendingDownloadBodies = ArrayList<InputStream>()

    private val systemPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val request = activeSystemPermission
        activeSystemPermission = null
        val granted = request != null && request.permissions.all {
            result[it] == true || isPermissionGranted(it)
        }
        request?.onResult?.invoke(granted)
        drainSystemPermissions()
    }

    private val libraryLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val url = result.data?.getStringExtra(LibraryActivity.EXTRA_URL).orEmpty()
            val tab = currentTab
            if (url.isNotEmpty() && tab != null) {
                loadUri(tab, url)
            }
        }
    }

    private val extensionsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val url = result.data?.getStringExtra(ExtensionsActivity.EXTRA_URL).orEmpty()
            if (url.isNotEmpty()) {
                openExtensionOptions(url)
            }
        }
    }

    private val tabs = ArrayList<BrowserTab>()
    private var currentTab: BrowserTab? = null
    private var nextTabId = 1L
    private var showingPrivate = false
    private var privateTabsNotificationRequested = false
    private val closePrivateTabsHandler: () -> Unit = { closePrivateTabs() }

    private var panelState = PanelState.HIDDEN
    private var panelToken = 0
    private var imeVisible = false
    private var pendingAfterIme: (() -> Unit)? = null
    private var pendingAfterImeTimeout: Runnable? = null
    private var transitionAnimator: Animator? = null
    private var transitionPreview: Bitmap? = null
    private var newTabSnapshot: Bitmap? = null
    private var pageReveal: PageReveal? = null

    private val transitionMatrix = Matrix()
    private val fastOutSlowIn: Interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    private val thumbnailExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val contextExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())

    private val persistHandler = Handler(Looper.getMainLooper())
    private val persistRunnable = Runnable { persistTabs() }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            handleBack()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        settings = SettingsStore(this)
        appliedTrackingProtection = settings.trackingProtection

        root = findViewById(R.id.root)
        chrome = findViewById(R.id.chrome)
        toolbar = findViewById(R.id.toolbar)
        content = findViewById(R.id.content)
        addressBar = findViewById(R.id.address_bar)
        addressBarBox = findViewById(R.id.address_bar_box)
        addressSearchEngine = findViewById(R.id.address_search_engine)
        homeButton = findViewById(R.id.home_button)
        toolbarMenu = findViewById(R.id.toolbar_menu)
        toolbarSpacer = findViewById(R.id.toolbar_spacer)
        homePage = findViewById(R.id.home_page)
        homeBrand = findViewById(R.id.home_brand)
        homeSuggestions = findViewById(R.id.home_suggestions)
        homeSearchBox = findViewById(R.id.home_search_box)
        homeSearch = findViewById(R.id.home_search)
        homeSearchEngine = findViewById(R.id.home_search_engine)
        progressBar = findViewById(R.id.progress)
        geckoView = findViewById(R.id.geckoview)
        tabCountButton = findViewById(R.id.tab_count)
        privateBanner = findViewById(R.id.private_banner)
        tabPanel = findViewById(R.id.tab_panel)
        segmentPrivate = findViewById(R.id.segment_private)
        segmentNormal = findViewById(R.id.segment_normal)
        segmentPrivateIcon = findViewById(R.id.segment_private_icon)
        segmentNormalLabel = findViewById(R.id.segment_normal_label)
        segmentIndicator = findViewById(R.id.segment_indicator)
        tabGrid = findViewById(R.id.tab_grid)
        tabEmpty = findViewById(R.id.tab_empty)
        transitionLayer = findViewById(R.id.tab_transition)
        transitionImage = findViewById(R.id.tab_transition_thumbnail)
        findBar = findViewById(R.id.find_bar)
        findInput = findViewById(R.id.find_input)
        findCount = findViewById(R.id.find_count)
        findPrevious = findViewById(R.id.find_previous)
        findNext = findViewById(R.id.find_next)

        applyEdgeToEdgeInsets()
        showHome(private = false)

        homeButton.setOnClickListener { hideImeThen { goHome() } }
        toolbarMenu.setOnClickListener { hideImeThen { showBrowserMenu(toolbarMenu) } }
        tabCountButton.setOnClickListener { hideImeThen { toggleTabPanel() } }
        for (button in listOf(homeButton, toolbarMenu, tabCountButton, homeSearchEngine, homeSearchBox)) {
            attachGlassPress(button)
        }
        val closeTabPanel = findViewById<View>(R.id.close_tab_panel)
        val tabMenuButton = findViewById<View>(R.id.tab_menu)
        val newTabButton = findViewById<View>(R.id.new_tab_button)
        for (button in listOf(segmentNormal, segmentPrivate, closeTabPanel, tabMenuButton, newTabButton)) {
            attachGlassPress(button)
        }

        setupAddressInput(addressBar)
        setupAddressInput(homeSearch)
        homeSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                updateHomeSuggestions(s.toString())
            }
            override fun afterTextChanged(s: Editable) = Unit
        })
        addressSearchEngine.setOnClickListener {
            showSearchEngineMenu(addressBarBox, addressBar)
        }
        homeSearchEngine.setOnClickListener {
            showSearchEngineMenu(homeSearchBox, homeSearch)
        }
        updateSearchEngineButtons()
        setupFindBar()

        tabAdapter = TabAdapter()
        tabGrid.layoutManager = GridLayoutManager(this, 2)
        tabGrid.adapter = tabAdapter
        // Swallow touches so clicks do not fall through to the browser chrome.
        tabPanel.setOnClickListener { }
        transitionLayer.setOnClickListener { }

        closeTabPanel.setOnClickListener { hideTabPanel() }
        newTabButton.setOnClickListener {
            openNewTab(isPrivate = showingPrivate)
        }
        tabMenuButton.setOnClickListener { showTabMenu(it) }
        segmentPrivate.setOnClickListener { setSegment(privateSegment = true) }
        segmentNormal.setOnClickListener { setSegment(privateSegment = false) }
        segmentPrivate.addOnLayoutChangeListener { _, left, _, right, _, _, _, oldLeft, oldRight ->
            if (right - left != oldRight - oldLeft) {
                updateSegmentIndicator(animate = false)
            }
        }

        (application as? OxideApplication)?.closePrivateTabs = closePrivateTabsHandler

        maybeClearThenRestore {
            refreshChrome()
            refreshTabsUi()
            if (savedInstanceState == null) {
                handleViewIntent(intent)
            }
        }

        onBackPressedDispatcher.addCallback(this, backCallback)
    }

    override fun onResume() {
        super.onResume()
        downloadController.ensureRunning()
        syncTrackingProtection()
        if (::addressSearchEngine.isInitialized) {
            updateSearchEngineButtons()
        }
    }

    private fun syncTrackingProtection() {
        val level = settings.trackingProtection
        if (appliedTrackingProtection == level) {
            return
        }
        appliedTrackingProtection = level
        val enabled = level != TrackingProtection.OFF
        for (tab in tabs) {
            if (tab.session.isOpen) {
                try {
                    tab.session.settings.useTrackingProtection = enabled
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * "Delete browsing data on quit" is recorded when the app leaves the
     * foreground, because Android may kill the process without running any
     * cleanup. The pending delete runs here, before tabs are restored, so the
     * restored pages cannot immediately repopulate cookies or history.
     */
    private fun maybeClearThenRestore(onReady: () -> Unit) {
        val pending = settings.pendingClearOnExit
        if (pending) {
            settings.pendingClearOnExit = false
            if (settings.clearOnExit) {
                val clearTypes = settings.clearOnExitTypes
                if (ClearDataType.OPEN_TABS in clearTypes) {
                    // Drops the saved tab list so restoreTabs starts clean.
                    clearStoredTabs()
                }
                var resumed = false
                var timeout: Runnable? = null
                fun proceed(success: Boolean) {
                    if (resumed) {
                        return
                    }
                    resumed = true
                    timeout?.let(uiHandler::removeCallbacks)
                    if (!success) {
                        Toast.makeText(this, R.string.clear_data_failed, Toast.LENGTH_SHORT).show()
                    }
                    restoreTabs()
                    onReady()
                }
                BrowsingDataCleaner.clear(this, clearTypes) { success ->
                    uiHandler.post { proceed(success) }
                }
                // Never leave the browser blank if GeckoView's clear never
                // reports back; restoring tabs is better than hanging.
                val fallback = Runnable { proceed(true) }
                timeout = fallback
                uiHandler.postDelayed(fallback, CLEAR_ON_EXIT_TIMEOUT_MS)
                return
            }
        }
        restoreTabs()
        onReady()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent)
    }

    private fun closePrivateTabs() {
        for (tab in tabs.filter { it.isPrivate }) {
            closeTab(tab)
        }
        syncPrivateTabsNotification()
    }

    /** Opens a URL handed to Oxide because it is (or was chosen as) the browser. */
    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) {
            return
        }
        val uri = intent.data?.toString().orEmpty()
        if (!isWebUrl(uri)) {
            return
        }
        intent.data = null
        val parent = currentTab
        val tab = buildTab(isPrivate = false, openedFromLink = true, openerId = parent?.id)
        tabs.add(tab)
        selectTab(tab)
        loadUri(tab, uri)
        refreshTabsUi()
    }

    override fun onStop() {
        browserMenu?.dismiss()
        browserMenu = null
        contextMenu?.dismiss()
        contextMenu = null
        persistTabs()
        if (this::settings.isInitialized && settings.clearOnExit) {
            settings.pendingClearOnExit = true
        }
        super.onStop()
    }

    override fun onDestroy() {
        persistTabs()
        if (isFinishing) {
            // A real close (all tabs closed or Back) should apply "When opened"
            // again on the next launch; a recreation (language change) should not.
            (application as? OxideApplication)?.tabsRestored = false
        }
        activeSystemPermission?.onResult?.invoke(false)
        activeSystemPermission = null
        for (request in pendingSystemPermissions) {
            request.onResult(false)
        }
        pendingSystemPermissions.clear()
        for (body in pendingDownloadBodies) {
            runCatching { body.close() }
        }
        pendingDownloadBodies.clear()
        contextMenu?.dismiss()
        contextMenu = null
        contextExecutor.shutdownNow()
        shutdownTransitions()
        persistHandler.removeCallbacksAndMessages(null)
        uiHandler.removeCallbacksAndMessages(null)
        thumbnailExecutor.shutdownNow()
        if (this::geckoView.isInitialized) {
            geckoView.releaseSession()
        }
        for (tab in tabs) {
            tab.session.close()
        }
        tabs.clear()
        currentTab = null
        PrivateTabsNotification.cancel(this)
        (application as? OxideApplication)?.let { app ->
            if (app.closePrivateTabs === closePrivateTabsHandler) {
                app.closePrivateTabs = null
            }
        }
        super.onDestroy()
    }

    // --- Tabs -------------------------------------------------------------

    private fun restoreTabs() {
        val app = application as OxideApplication
        val firstRestoreInProcess = !app.tabsRestored
        app.tabsRestored = true

        if (firstRestoreInProcess && settings.startPageMode == StartPageMode.HOME) {
            clearStoredTabs()
            val tab = buildTab(isPrivate = false, openedFromLink = false, openerId = null)
            tabs.add(tab)
            selectTab(tab)
            return
        }

        val decodedTabs = TabStorage.decode(prefs.getString(KEY_TABS, null))
        val now = System.currentTimeMillis()
        val savedTabs = TabExpiry.filterActive(decodedTabs, settings.tabClosePolicy, now)
        val keptIds = savedTabs.mapTo(HashSet()) { it.id }
        for (expired in decodedTabs) {
            if (expired.id !in keptIds) {
                ThumbnailStore.delete(ThumbnailStore.fileFor(cacheDir, expired.id))
            }
        }
        val selectedId = prefs.getLong(KEY_SELECTED_TAB, -1L)

        if (savedTabs.isEmpty()) {
            val tab = buildTab(isPrivate = false, openedFromLink = false, openerId = null)
            tabs.add(tab)
            selectTab(tab)
            return
        }

        var selected: BrowserTab? = null
        for (saved in savedTabs) {
            nextTabId = maxOf(nextTabId, saved.id + 1)
            val session = createSession(isPrivate = false)
            val tab = BrowserTab(
                id = saved.id,
                isPrivate = false,
                openedFromLink = saved.openedFromLink,
                openerId = saved.openerId,
                session = session,
            )
            tab.url = saved.url
            tab.title = saved.title
            tab.lastUsed = if (saved.lastUsed > 0L) saved.lastUsed else now
            attachDelegates(tab)
            tabs.add(tab)

            val state = saved.state?.let { GeckoSession.SessionState.fromString(it) }
            if (state != null) {
                tab.isHome = false
                ensureSessionOpen(tab)
                tab.session.restoreState(state)
            } else if (saved.url.isNotEmpty()) {
                tab.isHome = false
                ensureSessionOpen(tab)
                tab.session.loadUri(UrlUtils.stripTrackingParams(saved.url))
            } else {
                tab.isHome = true
            }

            if (tab.isHome) {
                ThumbnailStore.delete(ThumbnailStore.fileFor(cacheDir, tab.id))
            } else {
                tab.thumbnail = ThumbnailStore.load(ThumbnailStore.fileFor(cacheDir, tab.id))
            }

            if (saved.id == selectedId) {
                selected = tab
            }
        }
        selectTab(selected ?: tabs.first())
    }

    private fun buildTab(isPrivate: Boolean, openedFromLink: Boolean, openerId: Long?): BrowserTab {
        val session = createSession(isPrivate)
        val tab = BrowserTab(nextTabId++, isPrivate, openedFromLink, openerId, session)
        attachDelegates(tab)
        return tab
    }

    private fun createSession(isPrivate: Boolean): GeckoSession {
        val sessionSettings = GeckoSessionSettings.Builder()
            .usePrivateMode(isPrivate)
            .suspendMediaWhenInactive(true)
            .useTrackingProtection(GeckoConfig.useTrackingProtection(settings))
            .build()
        return GeckoSession(sessionSettings)
    }

    private fun openNewTab(isPrivate: Boolean) {
        if (panelState == PanelState.OPENING || panelState == PanelState.CLOSING || pageReveal != null) {
            return
        }
        val parent = currentTab
        val tab = buildTab(isPrivate = isPrivate, openedFromLink = false, openerId = parent?.id)
        tabs.add(tab)

        val panelShown = panelState == PanelState.SHOWN && tabPanel.visibility == View.VISIBLE
        val animate = panelShown && animationsEnabled()
        val snapshot = if (animate) snapshotPanel() else null
        if (panelShown) {
            panelState = PanelState.CLOSING
            panelToken++
        }

        selectTab(tab)
        if (panelShown) {
            animateNewTabReveal(snapshot)
        }
        schedulePersist()
    }

    private fun selectTab(tab: BrowserTab) {
        if (tabs.none { it === tab }) {
            return
        }
        val previous = currentTab
        if (previous != null && previous !== tab) {
            // Capture while this tab is still the one attached to the view.
            captureThumbnail(previous)
            if (findBar.visibility == View.VISIBLE) {
                hideFindBar()
            }
        }
        currentTab = tab
        tab.lastUsed = System.currentTimeMillis()
        if (tab.isHome) {
            if (geckoView.session != null) {
                geckoView.releaseSession()
            }
        } else if (geckoView.session !== tab.session) {
            // Cover GeckoView's surface until the new session paints so its
            // white default background never flashes through a transition.
            geckoView.coverUntilFirstPaint(ContextCompat.getColor(this, R.color.chrome_bg))
            geckoView.setSession(tab.session)
        }
        addressBar.clearFocus()
        homeSearch.clearFocus()
        hideKeyboard()
        progressBar.visibility = View.INVISIBLE
        refreshChrome()
        refreshTabsUi()
        schedulePersist()
        syncExtensionActiveTab(tab)
    }

    /**
     * Tells GeckoView which tab is in front so extension actions and
     * tabs.query({active: true}) resolve against it. A home tab has no Gecko
     * window until its first navigation, so unless [openHomeSession] is set
     * the last real page stays the active tab.
     */
    private fun syncExtensionActiveTab(tab: BrowserTab, openHomeSession: Boolean = false) {
        val session = tab.session
        if (!session.isOpen) {
            if (!openHomeSession || !tab.isHome) {
                return
            }
            ensureSessionOpen(tab)
        }
        val previous = extensionActiveSession
        if (previous === session) {
            return
        }
        extensionActiveSession = session
        if (previous != null && previous.isOpen) {
            extensions.setTabActive(previous, false)
        }
        extensions.setTabActive(session, true)
    }

    private fun clearExtensionActiveTab() {
        val session = extensionActiveSession ?: return
        extensionActiveSession = null
        if (session.isOpen) {
            extensions.setTabActive(session, false)
        }
    }

    private fun closeTab(tab: BrowserTab) {
        val index = tabs.indexOf(tab)
        if (index < 0) {
            return
        }
        val wasCurrent = tab === currentTab
        val nextId = TabStorage.selectionAfterClose(tabs.map { it.id }, index, tab.openerId)
        tab.closed = true
        tab.thumbnail = null
        if (!tab.isPrivate) {
            ThumbnailStore.delete(ThumbnailStore.fileFor(cacheDir, tab.id))
        }
        tabs.removeAt(index)

        if (wasCurrent) {
            val next = tabs.firstOrNull { it.id == nextId }
            if (next != null) {
                selectTab(next)
            } else {
                currentTab = null
                geckoView.releaseSession()
                clearExtensionActiveTab()
            }
        }

        // Closing a tab always closes its GeckoSession.
        revokePermissions(tab)
        tab.session.close()

        if (tabs.isEmpty()) {
            val replacement = buildTab(isPrivate = false, openedFromLink = false, openerId = null)
            tabs.add(replacement)
            selectTab(replacement)
            hideTabPanel()
        }

        refreshChrome()
        refreshTabsUi()
        schedulePersist()
    }

    private fun attachDelegates(tab: BrowserTab) {
        val session = tab.session

        session.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                tab.historyTracker.onPageStart(url)
                tab.loading = true
                if (tab === currentTab) {
                    progressBar.visibility = View.VISIBLE
                    refreshBrowserMenuState()
                }
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                if (tab !== currentTab || tab.isHome) {
                    return
                }
                if (progress in 1..99) {
                    progressBar.progress = progress
                    progressBar.visibility = View.VISIBLE
                } else {
                    progressBar.visibility = View.INVISIBLE
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                tab.loading = false
                if (!tab.isPrivate) {
                    tab.historyTracker.onPageStop(tab.url, success, tab.title)?.let {
                        history.record(it.url, it.title)
                    }
                }
                if (tab === currentTab) {
                    progressBar.visibility = View.INVISIBLE
                    refreshBrowserMenuState()
                    if (findBar.visibility == View.VISIBLE && findInput.text.isNotEmpty() && !tab.isHome) {
                        performFind(findInput.text.toString(), backward = false)
                    }
                }
            }

            override fun onSessionStateChange(session: GeckoSession, state: GeckoSession.SessionState) {
                if (tab.isHome) {
                    return
                }
                tab.sessionState = state.toString()
                if (!tab.isPrivate) {
                    schedulePersist()
                }
            }
        })

        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (tab.isHome) {
                    return
                }
                tab.url = url.orEmpty()
                if (tab === currentTab && !addressBar.hasFocus()) {
                    addressBar.setText(tab.url)
                }
                if (!tab.isPrivate) {
                    schedulePersist()
                }
                if (tab === currentTab) {
                    findCount.text = ""
                    refreshBrowserMenuState()
                }
                if (tabPanel.visibility == View.VISIBLE) {
                    tabAdapter.notifyDataSetChanged()
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                tab.canGoBack = canGoBack
                if (tab === currentTab) {
                    refreshBrowserMenuState()
                }
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                tab.canGoForward = canGoForward
                if (tab === currentTab) {
                    refreshBrowserMenuState()
                }
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
                return handleNewSession(session, uri)
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> {
                if (!ExternalLinks.isExternal(request.uri)) {
                    tab.historyTracker.onLoadRequest(request.uri, request.isRedirect)
                    return GeckoResult.allow()
                }
                // Never launch another app from a redirect or a page-initiated
                // background navigation; only a real tap may leave the browser.
                if (!request.hasUserGesture || request.isRedirect) {
                    return GeckoResult.deny()
                }
                when (settings.externalLinkPolicy) {
                    ExternalLinkPolicy.NEVER -> Unit
                    ExternalLinkPolicy.ALWAYS -> launchExternalLink(request.uri)
                    ExternalLinkPolicy.ASK -> confirmExternalLink(request.uri)
                }
                return GeckoResult.deny()
            }
        })

        // Workaround for Bug 1758212, as recommended by the GeckoView docs.
        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (tab.isHome) {
                    return
                }
                tab.title = title.orEmpty()
                if (!tab.isPrivate) {
                    tab.historyTracker.onTitleChange(tab.url, tab.title)?.let {
                        history.record(it.url, it.title)
                    }
                    val historyTitle = HistoryVisitFilter.historyTitle(tab.url, tab.title)
                    if (historyTitle.isNotEmpty()) {
                        history.updateTitle(tab.url, historyTitle)
                    }
                    bookmarks.updateTitle(tab.url, tab.title)
                    schedulePersist()
                }
                if (tabPanel.visibility == View.VISIBLE) {
                    tabAdapter.notifyDataSetChanged()
                }
            }

            override fun onCloseRequest(session: GeckoSession) {
                closeTab(tab)
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                handleExternalResponse(tab, response)
            }

            override fun onContextMenu(
                session: GeckoSession,
                x: Int,
                y: Int,
                element: GeckoSession.ContentDelegate.ContextElement,
            ) {
                if (tab === currentTab && !tab.isHome) {
                    showContextMenu(tab, element)
                }
            }

            // GeckoView 162 reports both a composited frame and a contentful
            // paint. Either one means the new session has something on screen;
            // onFirstComposite is the one that fires again after a tab is
            // reattached to the view.
            override fun onFirstComposite(session: GeckoSession) {
                onSessionPainted(tab)
            }

            override fun onFirstContentfulPaint(session: GeckoSession) {
                onSessionPainted(tab)
            }
        })

        session.setHistoryDelegate(object : GeckoSession.HistoryDelegate {
            override fun onVisited(
                session: GeckoSession,
                url: String,
                lastVisitedURL: String?,
                flags: Int,
            ): GeckoResult<Boolean> {
                if (tab.isPrivate) {
                    return GeckoResult.fromValue(false)
                }
                tab.historyTracker.onVisited(url, flags)?.let {
                    history.record(it.url, it.title)
                }
                return GeckoResult.fromValue(true)
            }

            override fun getVisited(
                session: GeckoSession,
                urls: Array<String>,
            ): GeckoResult<BooleanArray> {
                if (tab.isPrivate) {
                    return GeckoResult.fromValue(BooleanArray(urls.size))
                }
                return GeckoResult.fromValue(history.visited(urls))
            }
        })

        session.setPermissionDelegate(object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                session: GeckoSession,
                permission: GeckoSession.PermissionDelegate.ContentPermission,
            ): GeckoResult<Int> {
                val kind = SitePermissionKind.fromGeckoPermission(permission.permission)
                    ?: return GeckoResult.fromValue(
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
                    )
                val privateMode = permission.privateMode || session.settings.usePrivateMode
                val decision = contentDecision(
                    permission.uri,
                    kind,
                    privateMode,
                    permission.permission,
                )
                if (kind == SitePermissionKind.AUTOPLAY) {
                    return GeckoResult.fromValue(
                        if (decision == SiteDecision.ALLOW) {
                            GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                        } else {
                            GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                        },
                    )
                }
                when (decision) {
                    SiteDecision.DENY -> return GeckoResult.fromValue(
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
                    )
                    SiteDecision.ALLOW -> {
                        val result = GeckoResult<Int>()
                        completeWithAndroidPermission(kind, result)
                        return result
                    }
                    null -> Unit
                }

                val result = GeckoResult<Int>()
                showPermissionPrompt(
                    origin = permission.uri,
                    labelRes = SitePermissionAndroid.promptLabelRes(kind),
                    onAllow = {
                        completeWithAndroidPermission(kind, result) {
                            saveDecision(permission.uri, kind, SiteDecision.ALLOW, privateMode)
                        }
                    },
                    onDeny = {
                        saveDecision(permission.uri, kind, SiteDecision.DENY, privateMode)
                        result.complete(
                            GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
                        )
                    },
                )
                return result
            }

            override fun onMediaPermissionRequest(
                session: GeckoSession,
                uri: String,
                videoSources: Array<GeckoSession.PermissionDelegate.MediaSource>?,
                audioSources: Array<GeckoSession.PermissionDelegate.MediaSource>?,
                callback: GeckoSession.PermissionDelegate.MediaCallback,
            ) {
                val camera = videoSources?.firstOrNull {
                    it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_CAMERA
                }
                val microphone = audioSources?.firstOrNull {
                    it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_MICROPHONE ||
                        it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_AUDIOCAPTURE
                }
                if (camera == null && microphone == null) {
                    callback.reject()
                    return
                }

                val privateMode = session.settings.usePrivateMode
                val kinds = buildList {
                    if (camera != null) add(SitePermissionKind.CAMERA)
                    if (microphone != null) add(SitePermissionKind.MICROPHONE)
                }
                val decisions = kinds.map { it to mediaDecision(uri, it, privateMode) }
                if (decisions.any { it.second == SiteDecision.DENY }) {
                    callback.reject()
                    return
                }
                if (decisions.all { it.second == SiteDecision.ALLOW }) {
                    grantMedia(camera, microphone, callback)
                    return
                }

                val labelRes = when {
                    camera != null && microphone != null ->
                        R.string.permission_dialog_camera_and_microphone
                    camera != null -> R.string.settings_site_permission_camera
                    else -> R.string.settings_site_permission_microphone
                }

                showPermissionPrompt(
                    origin = uri,
                    labelRes = labelRes,
                    onAllow = {
                        grantMedia(camera, microphone, callback) {
                            kinds.forEach {
                                saveDecision(uri, it, SiteDecision.ALLOW, privateMode)
                            }
                        }
                    },
                    onDeny = {
                        kinds.forEach {
                            saveDecision(uri, it, SiteDecision.DENY, privateMode)
                        }
                        try {
                            callback.reject()
                        } catch (_: Exception) {
                        }
                    },
                )
            }

            override fun onAndroidPermissionsRequest(
                session: GeckoSession,
                permissions: Array<String>?,
                callback: GeckoSession.PermissionDelegate.Callback,
            ) {
                val requested = permissions?.let { values ->
                    Array(values.size) { index -> values[index] }
                } ?: emptyArray()
                requestSystemPermissions(requested) { granted ->
                    try {
                        if (granted) {
                            callback.grant()
                        } else {
                            callback.reject()
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        })
    }

    private fun contentDecision(
        uri: String,
        kind: SitePermissionKind,
        privateMode: Boolean,
        geckoPermission: Int,
    ): SiteDecision? {
        storedDecision(uri, kind, privateMode)?.let { return it }
        if (kind == SitePermissionKind.AUTOPLAY) {
            val allowed = when (settings.autoplayPolicy) {
                AutoplayPolicy.ALLOW_ALL -> true
                AutoplayPolicy.BLOCK_AUDIO_ONLY ->
                    geckoPermission == GeckoContentPermission.AUTOPLAY_INAUDIBLE
                AutoplayPolicy.BLOCK_ALL -> false
            }
            return if (allowed) SiteDecision.ALLOW else SiteDecision.DENY
        }
        return if (settings.sitePermission(kind) == SitePermissionPolicy.BLOCK) {
            SiteDecision.DENY
        } else {
            null
        }
    }

    private fun mediaDecision(
        uri: String,
        kind: SitePermissionKind,
        privateMode: Boolean,
    ): SiteDecision? {
        storedDecision(uri, kind, privateMode)?.let { return it }
        return if (settings.sitePermission(kind) == SitePermissionPolicy.BLOCK) {
            SiteDecision.DENY
        } else {
            null
        }
    }

    private fun storedDecision(
        uri: String,
        kind: SitePermissionKind,
        privateMode: Boolean,
    ): SiteDecision? {
        if (privateMode) {
            return null
        }
        val origin = SitePermissionStore.normalizeOrigin(uri) ?: return null
        return sitePermissions.decision(origin, kind)
    }

    private fun saveDecision(
        uri: String,
        kind: SitePermissionKind,
        decision: SiteDecision,
        privateMode: Boolean,
    ) {
        if (privateMode) {
            return
        }
        val origin = SitePermissionStore.normalizeOrigin(uri) ?: return
        sitePermissions.set(origin, kind, decision)
    }

    /** Requests an Android runtime permission only when the site actually needs it. */
    private fun completeWithAndroidPermission(
        kind: SitePermissionKind,
        result: GeckoResult<Int>,
        onGranted: () -> Unit = {},
    ) {
        val permission = kind.androidPermission
        if (permission == null ||
            !isApplicablePermission(permission) ||
            isPermissionGranted(permission)
        ) {
            onGranted()
            result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
            return
        }
        requestSystemPermissions(arrayOf(permission)) { granted ->
            if (granted) {
                onGranted()
                result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
            } else {
                result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
            }
        }
    }

    private fun grantMedia(
        camera: GeckoSession.PermissionDelegate.MediaSource?,
        microphone: GeckoSession.PermissionDelegate.MediaSource?,
        callback: GeckoSession.PermissionDelegate.MediaCallback,
        onGranted: () -> Unit = {},
    ) {
        val androidPermissions = ArrayList<String>(2)
        if (camera != null) {
            androidPermissions.add(Manifest.permission.CAMERA)
        }
        if (microphone != null) {
            androidPermissions.add(Manifest.permission.RECORD_AUDIO)
        }
        requestSystemPermissions(androidPermissions.toTypedArray()) { granted ->
            try {
                if (granted) {
                    onGranted()
                    callback.grant(camera, microphone)
                } else {
                    callback.reject()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun showPermissionPrompt(
        origin: String,
        labelRes: Int,
        onAllow: () -> Unit,
        onDeny: () -> Unit,
    ) {
        if (isFinishing || isDestroyed) {
            onDeny()
            return
        }
        val host = Uri.parse(origin).host?.takeIf { it.isNotEmpty() } ?: origin
        val label = getString(labelRes)
        OxideDialog(this)
            .setTitle(getString(R.string.permission_dialog_title, label))
            .setMessage(getString(R.string.permission_dialog_message, host, label))
            .setNegativeButton(R.string.permission_deny) { onDeny() }
            .setPositiveButton(R.string.permission_allow) { onAllow() }
            .setOnCancelListener { onDeny() }
            .show()
    }

    private fun showContextMenu(
        tab: BrowserTab,
        element: GeckoSession.ContentDelegate.ContextElement,
    ) {
        if (isFinishing || isDestroyed) {
            return
        }
        val link = element.linkUri?.trim().orEmpty()
        val src = element.srcUri?.trim().orEmpty()
        val image = element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE &&
            src.isNotEmpty()
        val media = (
            element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO ||
                element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO
            ) && src.isNotEmpty()
        if (link.isEmpty() && !image && !media) {
            return
        }

        val sections = ArrayList<ContextMenu.Section>(2)
        if (link.isNotEmpty() && !media) {
            sections.add(contextLinkActions(tab, link))
        }
        if (image) {
            sections.add(contextImageActions(tab, src))
        }
        if (media) {
            sections.add(contextMediaActions(tab, src, element.type))
        }
        if (sections.isEmpty()) {
            return
        }
        val header = when {
            media -> src
            link.isNotEmpty() -> link
            else -> src
        }

        browserMenu?.dismiss()
        browserMenu = null
        contextMenu?.dismiss()
        val menu = ContextMenu(this) { dismissed ->
            if (contextMenu === dismissed) {
                contextMenu = null
            }
        }
        contextMenu = menu
        menu.show(root, header, sections.toList())
    }

    private fun contextLinkActions(tab: BrowserTab, link: String): ContextMenu.Section =
        ContextMenu.Section(
            listOf(
                ContextMenu.Action(
                    R.drawable.ic_globe,
                    R.string.context_open_new_tab,
                ) {
                    openUrlInNewTab(link, tab.isPrivate)
                },
                ContextMenu.Action(
                    R.drawable.ic_mask,
                    R.string.context_open_private_tab,
                ) {
                    openUrlInNewTab(link, true)
                },
                ContextMenu.Action(
                    R.drawable.ic_copy,
                    R.string.copy_link,
                ) {
                    copyContextLink(link)
                },
                ContextMenu.Action(
                    R.drawable.ic_share,
                    R.string.context_share_link,
                ) {
                    shareContextLink(link)
                },
            ),
        )

    private fun contextImageActions(tab: BrowserTab, src: String): ContextMenu.Section {
        val actions = ArrayList<ContextMenu.Action>(5)
        actions.add(
            ContextMenu.Action(
                R.drawable.ic_globe,
                R.string.context_open_image_new_tab,
            ) {
                openUrlInNewTab(src, tab.isPrivate)
            },
        )
        if (isSavableContextUrl(src)) {
            actions.add(
                ContextMenu.Action(
                    R.drawable.ic_download,
                    R.string.context_save_image,
                ) {
                    saveContextResource(tab, src, "image")
                },
            )
        }
        actions.add(
            ContextMenu.Action(
                R.drawable.ic_copy,
                R.string.context_copy_image,
            ) {
                fetchContextImage(tab, src, share = false)
            },
        )
        actions.add(
            ContextMenu.Action(
                R.drawable.ic_share,
                R.string.context_share_image,
            ) {
                fetchContextImage(tab, src, share = true)
            },
        )
        actions.add(
            ContextMenu.Action(
                R.drawable.ic_copy,
                R.string.context_copy_image_location,
            ) {
                copyContextLink(src)
            },
        )
        return ContextMenu.Section(actions)
    }

    private fun contextMediaActions(
        tab: BrowserTab,
        src: String,
        type: Int,
    ): ContextMenu.Section {
        val actions = ArrayList<ContextMenu.Action>(3)
        actions.add(
            ContextMenu.Action(
                R.drawable.ic_globe,
                R.string.context_open_new_tab,
            ) {
                openUrlInNewTab(src, tab.isPrivate)
            },
        )
        if (isSavableContextUrl(src)) {
            actions.add(
                ContextMenu.Action(
                    R.drawable.ic_download,
                    R.string.context_save_file,
                ) {
                    val fallback = if (
                        type == GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO
                    ) {
                        "audio"
                    } else {
                        "video"
                    }
                    saveContextResource(tab, src, fallback)
                },
            )
        }
        actions.add(
            ContextMenu.Action(
                R.drawable.ic_copy,
                R.string.copy_link,
            ) {
                copyContextLink(src)
            },
        )
        return ContextMenu.Section(actions)
    }

    private fun openUrlInNewTab(url: String, isPrivate: Boolean) {
        if (url.isEmpty() || isFinishing || isDestroyed) {
            return
        }
        val parent = currentTab
        val tab = buildTab(isPrivate = isPrivate, openedFromLink = true, openerId = parent?.id)
        tabs.add(tab)
        selectTab(tab)
        loadUri(tab, url)
        refreshTabsUi()
    }

    private fun copyContextLink(url: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(
            ClipData.newPlainText(getString(R.string.copy_link), url),
        )
        Toast.makeText(this, R.string.link_copied, Toast.LENGTH_SHORT).show()
    }

    private fun shareContextLink(url: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        try {
            startActivity(Intent.createChooser(send, getString(R.string.share_via)))
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }

    private fun saveContextResource(tab: BrowserTab, url: String, fallbackBase: String) {
        if (!isSavableContextUrl(url)) {
            return
        }
        val executor = contextWebExecutor()
        val referrer = tab.url.takeIf {
            it != url && it.startsWith("http", ignoreCase = true)
        }.orEmpty()
        contextExecutor.execute {
            val source = try {
                fetchContextDownload(executor, url, tab.isPrivate, fallbackBase, referrer)
            } catch (_: Exception) {
                null
            }
            uiHandler.post {
                if (isFinishing || isDestroyed) {
                    runCatching { source?.body?.close() }
                    return@post
                }
                if (source == null) {
                    Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
                    return@post
                }
                if (isDangerousDownload(source.info)) {
                    confirmDangerousDownload(source.info, source.body, tab.isPrivate)
                } else {
                    Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show()
                    beginDownload(source.info, source.body, tab.isPrivate)
                }
            }
        }
    }

    private fun fetchContextDownload(
        executor: GeckoWebExecutor,
        url: String,
        isPrivate: Boolean,
        fallbackBase: String,
        referrer: String,
    ): DownloadSource? {
        if (url.startsWith("data:", ignoreCase = true)) {
            return downloadFromDataUrl(url, fallbackBase, referrer)
        }
        val request = WebRequest.Builder(url)
            .method("GET")
            .header("Accept", "*/*")
            .build()
        val flags = if (isPrivate) {
            GeckoWebExecutor.FETCH_FLAGS_PRIVATE
        } else {
            GeckoWebExecutor.FETCH_FLAGS_NONE
        }
        val result = executor.fetch(request, flags)
        val response = try {
            result.poll(CONTEXT_FETCH_TIMEOUT_MS) ?: throw IOException("Context fetch timed out")
        } catch (e: Throwable) {
            result.cancel()
            if (e is IOException) throw e
            throw IOException(e.message ?: "Context fetch failed", e)
        }
        val body = response.body
        if (response.statusCode !in 200..299 || body == null) {
            runCatching { body?.close() }
            throw IOException("Context fetch failed")
        }
        runCatching { response.setReadTimeoutMillis(0) }
        val info = downloadInfoFrom(response, referrer, fallbackBase)
        return DownloadSource(info, body)
    }

    private fun fetchContextImage(tab: BrowserTab, url: String, share: Boolean) {
        if (url.isEmpty()) {
            return
        }
        val executor = contextWebExecutor()
        contextExecutor.execute {
            val image = try {
                cacheContextImage(executor, url, tab.isPrivate)
            } catch (_: Exception) {
                null
            }
            uiHandler.post {
                if (isFinishing || isDestroyed) {
                    image?.first?.delete()
                    return@post
                }
                if (image == null) {
                    Toast.makeText(
                        this,
                        if (share) R.string.image_share_failed else R.string.image_copy_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@post
                }
                if (share) {
                    shareCachedImage(image)
                } else {
                    copyCachedImage(image)
                }
            }
        }
    }

    private fun cacheContextImage(
        executor: GeckoWebExecutor,
        url: String,
        isPrivate: Boolean,
    ): Pair<File, String>? {
        if (url.startsWith("data:", ignoreCase = true)) {
            val decoded = decodeDataUrl(url) ?: return null
            val mime = imageMime(decoded.mimeType, url)
            val file = contextImageFile(mime)
            return try {
                FileOutputStream(file).use { it.write(decoded.bytes) }
                file to mime
            } catch (_: Exception) {
                file.delete()
                null
            }
        }
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        val request = WebRequest.Builder(url)
            .method("GET")
            .header("Accept", "image/*,*/*;q=0.8")
            .build()
        val flags = if (isPrivate) {
            GeckoWebExecutor.FETCH_FLAGS_PRIVATE
        } else {
            GeckoWebExecutor.FETCH_FLAGS_NONE
        }
        val result = executor.fetch(request, flags)
        val response = try {
            result.poll(CONTEXT_FETCH_TIMEOUT_MS)
        } catch (_: Exception) {
            result.cancel()
            null
        }
        if (response == null) {
            result.cancel()
            return null
        }
        val body = response.body
        if (response.statusCode !in 200..299 || body == null) {
            runCatching { body?.close() }
            return null
        }
        val mime = imageMime(response.headers["content-type"], url)
        val file = contextImageFile(mime)
        return try {
            body.use { input ->
                FileOutputStream(file).use { output ->
                    val buffer = ByteArray(CONTEXT_IMAGE_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) {
                            break
                        }
                        output.write(buffer, 0, count)
                    }
                }
            }
            file to mime
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    private fun imageMime(contentType: String?, url: String): String {
        val header = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (header.startsWith("image/")) {
            return header
        }
        val extension = url
            .substringBefore('#')
            .substringBefore('?')
            .substringAfterLast('.', "")
            .lowercase()
        val fromUrl = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(extension)
            ?.takeIf { it.startsWith("image/") }
        return fromUrl ?: "image/jpeg"
    }

    private fun contextImageFile(mime: String): File {
        val dir = File(cacheDir, "context-share").apply { mkdirs() }
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { file ->
            if (now - file.lastModified() > CONTEXT_IMAGE_MAX_AGE_MS) {
                file.delete()
            }
        }
        val extension = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mime.substringBefore(';'))
            ?.lowercase()
            ?.takeIf { it.matches(Regex("[a-z0-9]{1,5}")) }
            ?: "img"
        return File.createTempFile("image-", ".$extension", dir)
    }

    private fun copyCachedImage(image: Pair<File, String>) {
        try {
            val uri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                image.first,
            )
            val clipboard = getSystemService(ClipboardManager::class.java) ?: return
            clipboard.setPrimaryClip(
                ClipData.newUri(
                    contentResolver,
                    getString(R.string.image_clip_label),
                    uri,
                ),
            )
            Toast.makeText(this, R.string.image_copied, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.image_copy_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareCachedImage(image: Pair<File, String>) {
        try {
            val uri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                image.first,
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = image.second
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(
                    contentResolver,
                    getString(R.string.image_clip_label),
                    uri,
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.share_via)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.image_share_failed, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.image_share_failed, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.image_share_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun contextWebExecutor(): GeckoWebExecutor {
        contextWebExecutor?.let { return it }
        return GeckoWebExecutor(runtime).also { contextWebExecutor = it }
    }

    private fun handleExternalResponse(tab: BrowserTab, response: WebResponse) {
        val referrer = tab.url.takeIf {
            it != response.uri && it.startsWith("http", ignoreCase = true)
        }.orEmpty()
        val info = downloadInfoFrom(response, referrer)
        runCatching { response.setReadTimeoutMillis(0) }
        val body = response.body
        if (body == null) {
            Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
            return
        }
        if (isFinishing || isDestroyed) {
            runCatching { body.close() }
            return
        }
        if (isDangerousDownload(info)) {
            confirmDangerousDownload(info, body, tab.isPrivate)
            return
        }
        Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show()
        beginDownload(info, body, tab.isPrivate)
    }

    private fun confirmDangerousDownload(
        info: DownloadInfo,
        body: InputStream,
        isPrivate: Boolean,
    ) {
        pendingDownloadBodies.add(body)
        OxideDialog(this)
            .setTitle(R.string.download_confirm_title)
            .setMessage(getString(R.string.download_dangerous_message, info.fileName))
            .setNegativeButton(android.R.string.cancel) {
                releasePendingDownloadBody(body, close = true)
            }
            .setPositiveButton(R.string.download, destructive = true) {
                releasePendingDownloadBody(body, close = false)
                beginDownload(info, body, isPrivate)
            }
            .setOnCancelListener {
                releasePendingDownloadBody(body, close = true)
            }
            .show()
    }

    private fun releasePendingDownloadBody(body: InputStream, close: Boolean) {
        pendingDownloadBodies.remove(body)
        if (close) {
            runCatching { body.close() }
        }
    }

    private fun beginDownload(info: DownloadInfo, body: InputStream, isPrivate: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            requestSystemPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE)) { granted ->
                if (granted) {
                    downloadController.enqueue(info, isPrivate, body)
                } else {
                    runCatching { body.close() }
                    Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        // Notifications are optional here, so never hold the stream for the prompt.
        requestSystemPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) { }
        downloadController.enqueue(info, isPrivate, body)
    }

    private fun requestSystemPermissions(
        permissions: Array<String>,
        onResult: (Boolean) -> Unit,
    ) {
        val needed = permissions
            .filter { isApplicablePermission(it) && !isPermissionGranted(it) }
        if (needed.isEmpty()) {
            onResult(true)
            return
        }
        pendingSystemPermissions.addLast(
            SystemPermissionRequest(needed.toTypedArray(), onResult),
        )
        drainSystemPermissions()
    }

    private fun drainSystemPermissions() {
        if (activeSystemPermission != null) {
            return
        }
        val next = pendingSystemPermissions.removeFirstOrNull() ?: return
        activeSystemPermission = next
        try {
            systemPermissionLauncher.launch(next.permissions)
        } catch (_: Exception) {
            activeSystemPermission = null
            next.onResult(false)
            drainSystemPermissions()
        }
    }

    private fun isApplicablePermission(permission: String): Boolean =
        SitePermissionAndroid.isApplicable(this, permission)

    private fun isPermissionGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * target=_blank and window.open land here. The returned session has to be a
     * brand new, unopened GeckoSession: GeckoView opens it itself after this
     * callback returns, so we must not call open() or loadUri() on it.
     */
    private fun handleNewSession(source: GeckoSession, uri: String): GeckoResult<GeckoSession> {
        val parent = tabs.firstOrNull { it.session === source }
        val tab = buildTab(
            isPrivate = parent?.isPrivate ?: false,
            openedFromLink = true,
            openerId = parent?.id,
        )
        tab.isHome = false
        tab.url = uri
        tabs.add(tab)
        selectTab(tab)
        tabAdapter.notifyDataSetChanged()
        schedulePersist()
        return GeckoResult.fromValue(tab.session)
    }

    // --- Tab panel --------------------------------------------------------

    private fun toggleTabPanel() {
        when (panelState) {
            PanelState.HIDDEN -> showTabPanel()
            PanelState.SHOWN -> hideTabPanel()
            PanelState.OPENING -> cancelPanelOpen()
            PanelState.CLOSING -> Unit
        }
    }

    private fun showTabPanel() {
        if (panelState != PanelState.HIDDEN) {
            return
        }
        addressBar.clearFocus()
        homeSearch.clearFocus()
        hideKeyboard()
        panelState = PanelState.OPENING
        val token = ++panelToken
        val tab = currentTab
        if (tab == null) {
            displayTabPanel(null, token)
            return
        }
        // Grab the page thumbnail while this tab is still attached to GeckoView.
        captureThumbnail(tab) { preview ->
            if (isFinishing || isDestroyed || token != panelToken || panelState != PanelState.OPENING) {
                preview?.recycle()
                return@captureThumbnail
            }
            displayTabPanel(preview, token)
        }
    }

    /**
     * Shows the tray from [preview], the current page as it looks right now.
     * The capture is owned by this method and is recycled when the shrink
     * animation ends or is cancelled.
     */
    private fun displayTabPanel(preview: Bitmap?, token: Int) {
        if (isFinishing || isDestroyed || token != panelToken || panelState != PanelState.OPENING) {
            preview?.recycle()
            return
        }
        showingPrivate = currentTab?.isPrivate == true
        refreshTabsUi()
        tabPanel.alpha = 1f
        tabPanel.visibility = View.VISIBLE
        segmentPrivate.doOnPreDraw { updateSegmentIndicator(animate = false) }

        // Open the tray with the active card at the top, so the shrink
        // animation always lands on a card that is fully on screen.
        val activeIndex = currentTab?.let { tabAdapter.indexOf(it) } ?: -1
        if (activeIndex >= 0) {
            (tabGrid.layoutManager as? GridLayoutManager)
                ?.scrollToPositionWithOffset(activeIndex, 0)
        }

        if (!animationsEnabled()) {
            preview?.recycle()
            panelState = PanelState.SHOWN
            return
        }
        if (preview == null) {
            fadePanelIn(token)
            return
        }
        // Make sure the grid really goes through a layout pass before reading
        // the card's bounds.
        tabGrid.requestLayout()
        tabGrid.doOnLayout {
            if (isFinishing || isDestroyed || token != panelToken || panelState != PanelState.OPENING) {
                preview.recycle()
                return@doOnLayout
            }
            val cardBounds = currentTab?.let { tabCardThumbnailBounds(it) }
            val pageBounds = boundsInTransition(geckoView)
            if (cardBounds == null || pageBounds == null) {
                preview.recycle()
                fadePanelIn(token)
                return@doOnLayout
            }
            transitionPreview = preview
            showTransitionImage(preview, RectF(pageBounds))
            startTransitionAnimation(
                TAB_TRANSITION_MS,
                onUpdate = { fraction ->
                    setTransitionImageRect(lerpRect(pageBounds, cardBounds, fraction))
                    // Hand the last quarter over to the card thumbnail that is
                    // already sitting at the destination.
                    transitionImage.alpha =
                        if (fraction <= 0.75f) 1f else 1f - (fraction - 0.75f) / 0.25f
                },
                onEnd = {
                    if (token != panelToken || panelState != PanelState.OPENING) {
                        return@startTransitionAnimation
                    }
                    finishPanelOpen()
                },
            )
        }
    }

    private fun fadePanelIn(token: Int) {
        if (token != panelToken || panelState != PanelState.OPENING) {
            return
        }
        tabPanel.alpha = 0f
        startTransitionAnimation(
            TAB_TRANSITION_MS,
            onUpdate = { fraction -> tabPanel.alpha = fraction },
            onEnd = {
                if (token != panelToken || panelState != PanelState.OPENING) {
                    return@startTransitionAnimation
                }
                tabPanel.alpha = 1f
                panelState = PanelState.SHOWN
            },
        )
    }

    private fun finishPanelOpen() {
        panelState = PanelState.SHOWN
        tabPanel.alpha = 1f
        hideTransitionOverlay()
        transitionPreview?.let { if (it !== currentTab?.thumbnail) it.recycle() }
        transitionPreview = null
    }

    private fun hideTabPanel() {
        when (panelState) {
            PanelState.HIDDEN, PanelState.CLOSING -> Unit
            PanelState.OPENING -> cancelPanelOpen()
            PanelState.SHOWN -> closePanel()
        }
    }

    private fun cancelPanelOpen() {
        panelToken++
        cancelTransitionAnimation()
        hideTransitionOverlay()
        transitionPreview?.let { if (it !== currentTab?.thumbnail) it.recycle() }
        transitionPreview = null
        tabPanel.alpha = 1f
        tabPanel.visibility = View.GONE
        panelState = PanelState.HIDDEN
    }

    private fun closePanel() {
        if (!animationsEnabled()) {
            closePanelImmediately()
            return
        }
        panelState = PanelState.CLOSING
        panelToken++
        showTransitionBlocker()
        startTransitionAnimation(
            TAB_TRANSITION_MS,
            onUpdate = { fraction -> tabPanel.alpha = 1f - fraction },
            onEnd = {
                if (panelState == PanelState.CLOSING) {
                    finishPanelClose()
                }
            },
        )
    }

    private fun finishPanelClose() {
        tabPanel.alpha = 1f
        tabPanel.visibility = View.GONE
        hideTransitionOverlay()
        panelState = PanelState.HIDDEN
    }

    private fun closePanelImmediately() {
        panelToken++
        cancelTransitionAnimation()
        hideTransitionOverlay()
        transitionPreview?.let { if (it !== currentTab?.thumbnail) it.recycle() }
        transitionPreview = null
        tabPanel.alpha = 1f
        tabPanel.visibility = View.GONE
        panelState = PanelState.HIDDEN
    }

    // --- Tab transitions --------------------------------------------------

    private fun selectTabFromTray(tab: BrowserTab) {
        if (panelState != PanelState.SHOWN || pageReveal != null) {
            return
        }
        if (tab === currentTab) {
            hideTabPanel()
            return
        }
        if (!animationsEnabled()) {
            selectTab(tab)
            closePanelImmediately()
            return
        }

        val thumbnail = tab.thumbnail
        val cardBounds = if (thumbnail != null) tabCardThumbnailBounds(tab) else null
        val pageBounds = if (thumbnail != null) boundsInTransition(geckoView) else null
        if (thumbnail == null || cardBounds == null || pageBounds == null) {
            // No thumbnail (or its card is not on screen): a plain fade.
            fadePanelOutForTab(tab)
            return
        }

        panelState = PanelState.CLOSING
        panelToken++
        val reveal = PageReveal(tab)
        pageReveal = reveal
        showTransitionImage(thumbnail, RectF(cardBounds))
        selectTab(tab)
        startRevealTimeout(reveal)
        startTransitionAnimation(
            TAB_TRANSITION_MS,
            onUpdate = { fraction ->
                setTransitionImageRect(lerpRect(cardBounds, pageBounds, fraction))
                tabPanel.alpha = 1f - fraction
            },
            onEnd = {
                if (pageReveal !== reveal) {
                    return@startTransitionAnimation
                }
                tabPanel.alpha = 1f
                tabPanel.visibility = View.GONE
                panelState = PanelState.HIDDEN
                reveal.growDone = true
                maybeRevealPage(reveal)
            },
        )
    }

    private fun fadePanelOutForTab(tab: BrowserTab) {
        panelState = PanelState.CLOSING
        panelToken++
        showTransitionBlocker()
        selectTab(tab)
        startTransitionAnimation(
            TAB_TRANSITION_MS,
            onUpdate = { fraction -> tabPanel.alpha = 1f - fraction },
            onEnd = {
                if (panelState != PanelState.CLOSING) {
                    return@startTransitionAnimation
                }
                tabPanel.alpha = 1f
                tabPanel.visibility = View.GONE
                hideTransitionOverlay()
                panelState = PanelState.HIDDEN
            },
        )
    }

    private fun startRevealTimeout(reveal: PageReveal) {
        val timeout = Runnable {
            if (pageReveal !== reveal || reveal.revealing) {
                return@Runnable
            }
            // Do not hold the thumbnail over the page forever if a paint
            // callback never arrives. GeckoView's own cover stays dark until
            // the page paints, so this cannot flash white.
            reveal.painted = true
            maybeRevealPage(reveal)
        }
        reveal.timeout = timeout
        uiHandler.postDelayed(timeout, REVEAL_TIMEOUT_MS)
    }

    private fun onSessionPainted(tab: BrowserTab) {
        val reveal = pageReveal ?: return
        if (reveal.tab !== tab) {
            return
        }
        reveal.painted = true
        maybeRevealPage(reveal)
    }

    private fun maybeRevealPage(reveal: PageReveal) {
        if (pageReveal !== reveal || !reveal.growDone || !reveal.painted || reveal.revealing) {
            return
        }
        reveal.revealing = true
        reveal.timeout?.let(uiHandler::removeCallbacks)
        reveal.timeout = null
        if (!animationsEnabled()) {
            finishPageReveal(reveal)
            return
        }
        startTransitionAnimation(
            REVEAL_FADE_MS,
            onUpdate = { fraction -> transitionImage.alpha = 1f - fraction },
            onEnd = {
                if (pageReveal === reveal) {
                    finishPageReveal(reveal)
                }
            },
        )
    }

    private fun finishPageReveal(reveal: PageReveal) {
        if (pageReveal !== reveal) {
            return
        }
        pageReveal = null
        reveal.timeout?.let(uiHandler::removeCallbacks)
        reveal.timeout = null
        hideTransitionOverlay()
    }

    /** New tab from the tray: the tray snapshot fades and scales away. */
    private fun animateNewTabReveal(snapshot: Bitmap?) {
        if (!animationsEnabled()) {
            snapshot?.recycle()
            tabPanel.alpha = 1f
            tabPanel.visibility = View.GONE
            hideTransitionOverlay()
            panelState = PanelState.HIDDEN
            return
        }
        if (snapshot == null) {
            animateNewTabRevealWithoutSnapshot()
            return
        }
        val panelBounds = boundsInTransition(tabPanel)
        if (panelBounds == null) {
            snapshot.recycle()
            animateNewTabRevealWithoutSnapshot()
            return
        }

        newTabSnapshot = snapshot
        val startRect = RectF(panelBounds)
        val centerX = startRect.centerX()
        val centerY = startRect.centerY()
        val endRect = RectF(
            centerX - startRect.width() * 0.53f,
            centerY - startRect.height() * 0.53f,
            centerX + startRect.width() * 0.53f,
            centerY + startRect.height() * 0.53f,
        )

        // Put the snapshot above the tray before hiding the real one so the
        // switch is atomic within the frame.
        transitionImage.setImageBitmap(snapshot)
        transitionImage.alpha = 1f
        transitionImage.visibility = View.VISIBLE
        setTransitionImageRect(startRect)
        transitionLayer.visibility = View.VISIBLE
        tabPanel.alpha = 1f
        tabPanel.visibility = View.GONE

        startTransitionAnimation(
            TAB_TRANSITION_MS,
            onUpdate = { fraction ->
                setTransitionImageRect(lerpRectF(startRect, endRect, fraction))
                transitionImage.alpha = 1f - fraction
            },
            onEnd = {
                hideTransitionOverlay()
                newTabSnapshot?.recycle()
                newTabSnapshot = null
                panelState = PanelState.HIDDEN
            },
        )
    }

    private fun animateNewTabRevealWithoutSnapshot() {
        if (tabPanel.visibility != View.VISIBLE) {
            hideTransitionOverlay()
            panelState = PanelState.HIDDEN
            return
        }
        showTransitionBlocker()
        tabPanel.pivotX = tabPanel.width / 2f
        tabPanel.pivotY = tabPanel.height / 2f
        startTransitionAnimation(
            TAB_TRANSITION_MS,
            onUpdate = { fraction ->
                tabPanel.alpha = 1f - fraction
                val scale = 1f + 0.05f * fraction
                tabPanel.scaleX = scale
                tabPanel.scaleY = scale
            },
            onEnd = {
                tabPanel.alpha = 1f
                tabPanel.scaleX = 1f
                tabPanel.scaleY = 1f
                tabPanel.visibility = View.GONE
                hideTransitionOverlay()
                panelState = PanelState.HIDDEN
            },
        )
    }

    private fun snapshotPanel(): Bitmap? {
        val width = tabPanel.width
        val height = tabPanel.height
        if (width <= 0 || height <= 0) {
            return null
        }
        val scaledWidth = max(1, width / 2)
        val scaledHeight = max(1, height / 2)
        return try {
            val bitmap = Bitmap.createBitmap(scaledWidth, scaledHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.scale(scaledWidth.toFloat() / width, scaledHeight.toFloat() / height)
            tabPanel.draw(canvas)
            bitmap
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun tabCardThumbnailBounds(tab: BrowserTab): Rect? {
        val index = tabAdapter.indexOf(tab)
        if (index < 0) {
            return null
        }
        val itemView = tabGrid.layoutManager?.findViewByPosition(index)
            ?: tabGrid.findViewHolderForAdapterPosition(index)?.itemView
            ?: return null
        val thumbnail = itemView.findViewById<View>(R.id.tab_thumbnail) ?: return null
        return boundsInTransition(thumbnail)
    }

    private fun boundsInTransition(view: View): Rect? {
        if (view.width <= 0 || view.height <= 0) {
            return null
        }
        val viewLocation = IntArray(2)
        view.getLocationInWindow(viewLocation)
        val baseLocation = IntArray(2)
        transitionLayer.getLocationInWindow(baseLocation)
        val left = viewLocation[0] - baseLocation[0]
        val top = viewLocation[1] - baseLocation[1]
        return Rect(left, top, left + view.width, top + view.height)
    }

    private fun showTransitionImage(bitmap: Bitmap, rect: RectF) {
        transitionImage.setImageBitmap(bitmap)
        transitionImage.alpha = 1f
        transitionImage.visibility = View.VISIBLE
        setTransitionImageRect(rect)
        transitionLayer.visibility = View.VISIBLE
    }

    private fun showTransitionBlocker() {
        transitionImage.setImageDrawable(null)
        transitionImage.visibility = View.INVISIBLE
        transitionLayer.visibility = View.VISIBLE
    }

    private fun setTransitionImageRect(rect: RectF) {
        val drawable = transitionImage.drawable ?: return
        val bitmapWidth = drawable.intrinsicWidth.toFloat()
        val bitmapHeight = drawable.intrinsicHeight.toFloat()
        if (bitmapWidth <= 0f || bitmapHeight <= 0f || rect.width() <= 0f || rect.height() <= 0f) {
            return
        }
        // Uniform "cover" scaling, anchored at the top: the page capture keeps
        // its proportions, matches the card's top crop at the card bounds and
        // fills the page bounds 1:1.
        val scale = max(rect.width() / bitmapWidth, rect.height() / bitmapHeight)
        transitionMatrix.reset()
        transitionMatrix.setScale(scale, scale)
        transitionMatrix.postTranslate(
            rect.left + (rect.width() - bitmapWidth * scale) / 2f,
            rect.top,
        )
        transitionImage.imageMatrix = transitionMatrix
    }

    private fun hideTransitionOverlay() {
        transitionImage.setImageDrawable(null)
        transitionMatrix.reset()
        transitionImage.imageMatrix = transitionMatrix
        transitionImage.alpha = 1f
        transitionImage.visibility = View.INVISIBLE
        transitionLayer.visibility = View.INVISIBLE
    }

    private fun lerpRect(from: Rect, to: Rect, fraction: Float): RectF =
        RectF(
            from.left + (to.left - from.left) * fraction,
            from.top + (to.top - from.top) * fraction,
            from.right + (to.right - from.right) * fraction,
            from.bottom + (to.bottom - from.bottom) * fraction,
        )

    private fun lerpRectF(from: RectF, to: RectF, fraction: Float): RectF =
        RectF(
            from.left + (to.left - from.left) * fraction,
            from.top + (to.top - from.top) * fraction,
            from.right + (to.right - from.right) * fraction,
            from.bottom + (to.bottom - from.bottom) * fraction,
        )

    private fun startTransitionAnimation(
        durationMs: Long,
        onUpdate: (Float) -> Unit,
        onEnd: () -> Unit,
    ) {
        transitionAnimator?.cancel()
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animator.duration = durationMs
        animator.interpolator = fastOutSlowIn
        animator.addUpdateListener { onUpdate(it.animatedFraction) }
        animator.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (transitionAnimator === animation) {
                    transitionAnimator = null
                }
                if (!cancelled) {
                    onEnd()
                }
            }
        })
        transitionAnimator = animator
        animator.start()
    }

    private fun cancelTransitionAnimation() {
        transitionAnimator?.cancel()
        transitionAnimator = null
    }

    private fun animationsEnabled(): Boolean {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            return false
        }
        return try {
            Settings.Global.getFloat(
                contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f &&
                Settings.Global.getFloat(
                    contentResolver,
                    Settings.Global.TRANSITION_ANIMATION_SCALE,
                    1f,
                ) > 0f &&
                Settings.Global.getFloat(
                    contentResolver,
                    Settings.Global.WINDOW_ANIMATION_SCALE,
                    1f,
                ) > 0f
        } catch (_: SecurityException) {
            true
        }
    }

    private fun shutdownTransitions() {
        panelToken++
        cancelTransitionAnimation()
        pageReveal?.timeout?.let(uiHandler::removeCallbacks)
        pageReveal = null
        if (this::transitionLayer.isInitialized) {
            hideTransitionOverlay()
        }
        transitionPreview?.let { if (it !== currentTab?.thumbnail) it.recycle() }
        transitionPreview = null
        newTabSnapshot?.recycle()
        newTabSnapshot = null
        panelState = PanelState.HIDDEN
    }

    private fun setSegment(privateSegment: Boolean) {
        if (showingPrivate == privateSegment) {
            return
        }
        showingPrivate = privateSegment
        refreshTabsUi()
        updateSegmentIndicator(animate = true)
        tabGrid.scrollToPosition(0)
    }

    private fun showTabMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.tab_tray_menu, popup.menu)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.close_all_tabs -> {
                    closeAllTabs()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun closeAllTabs() {
        for (tab in tabs.toList()) {
            closeTab(tab)
        }
    }

    private fun refreshTabsUi() {
        tabCountButton.text = tabs.size.toString()
        tabCountButton.contentDescription = getString(R.string.tab_count_description, tabs.size)
        val normalCount = tabs.count { !it.isPrivate }
        segmentNormalLabel.text = normalCount.toString()
        segmentNormal.contentDescription = "${getString(R.string.segment_normal)} $normalCount"
        updateSegmentUi()
        tabAdapter.submit()
        tabEmpty.visibility = if (tabAdapter.itemCount == 0) View.VISIBLE else View.GONE
        syncPrivateTabsNotification()
    }

    private fun syncPrivateTabsNotification() {
        val privateCount = tabs.count { it.isPrivate }
        if (privateCount == 0) {
            PrivateTabsNotification.cancel(this)
            return
        }
        if (!privateTabsNotificationRequested) {
            privateTabsNotificationRequested = true
            requestSystemPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) {
                syncPrivateTabsNotification()
            }
        }
        PrivateTabsNotification.show(this)
    }

    private fun updateSegmentUi() {
        val active = ContextCompat.getColor(this, R.color.glass_text_primary)
        val inactive = ContextCompat.getColor(this, R.color.glass_text_secondary)
        tabPanel.setBackgroundResource(
            if (showingPrivate) R.drawable.bg_home_glass_private else R.drawable.bg_home_glass,
        )
        segmentNormalLabel.setTextColor(if (showingPrivate) inactive else active)
        segmentPrivateIcon.imageTintList = ColorStateList.valueOf(if (showingPrivate) active else inactive)
    }

    private fun updateSegmentIndicator(animate: Boolean) {
        if (segmentPrivate.width <= 0) {
            return
        }
        val lineWidth = dp(48)
        val active = if (showingPrivate) segmentPrivate else segmentNormal
        val targetX = active.x + (active.width - lineWidth) / 2f
        if (segmentIndicator.translationX == targetX) {
            return
        }
        segmentIndicator.animate().cancel()
        if (animate && ValueAnimator.areAnimatorsEnabled()) {
            segmentIndicator.animate().translationX(targetX).setDuration(180L).start()
        } else {
            segmentIndicator.translationX = targetX
        }
    }

    // --- Thumbnails -------------------------------------------------------

    /**
     * Captures the page into the tab's thumbnail. When [onCaptured] is given,
     * the full-size capture is handed to it on the UI thread after the small
     * thumbnail has been stored; the callback owns that bitmap and must
     * recycle it. A null capture means there is nothing to animate.
     */
    private fun captureThumbnail(tab: BrowserTab, onCaptured: ((Bitmap?) -> Unit)? = null) {
        if (tab.closed || geckoView.session !== tab.session) {
            onCaptured?.invoke(null)
            return
        }
        try {
            geckoView.capturePixels().accept({ bitmap ->
                if (bitmap != null) {
                    storeThumbnail(tab, bitmap, onCaptured)
                } else {
                    onCaptured?.invoke(null)
                }
            }, {
                onCaptured?.invoke(null)
            })
        } catch (_: Exception) {
            onCaptured?.invoke(null)
        }
    }

    private fun storeThumbnail(tab: BrowserTab, bitmap: Bitmap, onCaptured: ((Bitmap?) -> Unit)?) {
        try {
            thumbnailExecutor.execute {
                val scaled = try {
                    ThumbnailStore.prepare(bitmap)
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
                if (scaled == null) {
                    uiHandler.post {
                        if (onCaptured != null) {
                            onCaptured(bitmap)
                        } else {
                            bitmap.recycle()
                        }
                    }
                    return@execute
                }
                // The raw capture only stays alive when the UI needs it for a
                // transition; otherwise it is recycled on this worker thread.
                val rawHandedOff = onCaptured != null && scaled !== bitmap
                if (scaled !== bitmap && !rawHandedOff) {
                    bitmap.recycle()
                }
                uiHandler.post {
                    val stillOpen = !tab.closed && tabs.any { it === tab }
                    if (!stillOpen || isFinishing || isDestroyed) {
                        scaled.recycle()
                        if (rawHandedOff) {
                            bitmap.recycle()
                        }
                        onCaptured?.invoke(null)
                        return@post
                    }
                    tab.thumbnail = scaled
                    if (!tab.isPrivate) {
                        ThumbnailStore.save(ThumbnailStore.fileFor(cacheDir, tab.id), scaled)
                    }
                    if (tabPanel.visibility == View.VISIBLE) {
                        tabAdapter.notifyDataSetChanged()
                    }
                    when {
                        onCaptured == null -> Unit
                        scaled === bitmap -> onCaptured(null)
                        else -> onCaptured(bitmap)
                    }
                }
            }
        } catch (_: Exception) {
            // The executor is already shut down, so the activity is going away.
            bitmap.recycle()
            onCaptured?.invoke(null)
        }
    }

    private fun setGeckoVisible(visible: Boolean) {
        val visibility = if (visible) View.VISIBLE else View.INVISIBLE
        geckoView.visibility = visibility
        // SurfaceView only hides its surface on its own visibility change, not
        // when its parent GeckoView turns invisible, so toggle it explicitly.
        (geckoView.getChildAt(0) as? SurfaceView)?.visibility = visibility
    }

    private fun showHome(private: Boolean) {
        homePage.visibility = View.VISIBLE
        setGeckoVisible(false)
        privateBanner.setBackgroundResource(android.R.color.transparent)
        root.setBackgroundResource(
            if (private) R.drawable.bg_home_glass_private else R.drawable.bg_home_glass,
        )
    }

    private fun showWeb() {
        homePage.visibility = View.GONE
        setGeckoVisible(true)
        privateBanner.setBackgroundResource(R.color.private_bg)
        root.setBackgroundResource(R.color.chrome_bg)
    }

    private fun refreshChrome() {
        val tab = currentTab
        val home = tab == null || tab.isHome
        val private = tab?.isPrivate == true
        if (home) {
            showHome(private)
        } else {
            showWeb()
        }
        addressBarBox.visibility = if (home) View.GONE else View.VISIBLE
        toolbarSpacer.visibility = if (home) View.VISIBLE else View.GONE

        privateBanner.visibility = if (private) View.VISIBLE else View.GONE
        homeSearchBox.setBackgroundResource(
            if (private) R.drawable.bg_home_search_private else R.drawable.bg_home_search,
        )
        val buttonBg = if (private) R.drawable.bg_glass_button_private else R.drawable.bg_glass_button
        val touchBg = if (private) R.drawable.bg_glass_touch_private else R.drawable.bg_glass_touch
        addressBarBox.setBackgroundResource(buttonBg)
        homeButton.setBackgroundResource(touchBg)
        toolbarMenu.setBackgroundResource(touchBg)
        tabCountButton.setBackgroundResource(touchBg)
        if (!home || private) {
            hideHomeSuggestions()
        }
        if (!addressBar.hasFocus()) {
            addressBar.setText(if (tab == null || tab.isHome) "" else tab.url)
        }
        if (!homeSearch.hasFocus()) {
            homeSearch.setText("")
        }
        if (home && findBar.visibility == View.VISIBLE) {
            hideFindBar()
        }
        refreshBrowserMenuState()
    }

    private fun attachGlassPress(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> scaleGlass(v, GLASS_PRESSED_SCALE)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> scaleGlass(v, 1f)
            }
            false
        }
    }

    private fun scaleGlass(view: View, value: Float) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            return
        }
        view.animate().scaleX(value).scaleY(value).setDuration(GLASS_PRESS_DURATION_MS).start()
    }

    private fun updateHomeSuggestions(raw: String) {
        val query = raw.trim()
        if (query.isEmpty() || currentTab?.isPrivate == true || !homePage.isShown) {
            hideHomeSuggestions()
            return
        }
        val matches = (bookmarks.all().map { it.url to it.title } +
            history.all().map { it.url to it.title })
            .distinctBy { it.first }
            .filter { (url, title) ->
                url.contains(query, ignoreCase = true) || title.contains(query, ignoreCase = true)
            }
            .take(GLASS_MAX_SUGGESTIONS)
        if (matches.isEmpty()) {
            hideHomeSuggestions()
            return
        }
        homeSuggestions.removeAllViews()
        for ((url, title) in matches) {
            val row = TextView(this).apply {
                text = title.ifEmpty { url }
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.glass_text_primary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setBackgroundResource(R.drawable.bg_glass_ripple)
                setOnClickListener { navigate(url) }
            }
            attachGlassPress(row)
            homeSuggestions.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        homeSuggestions.visibility = View.VISIBLE
        homeBrand.visibility = View.GONE
    }

    private fun hideHomeSuggestions() {
        homeSuggestions.removeAllViews()
        homeSuggestions.visibility = View.GONE
        homeBrand.visibility = View.VISIBLE
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private inner class TabAdapter : RecyclerView.Adapter<TabViewHolder>() {
        private val items = ArrayList<BrowserTab>()

        fun submit() {
            items.clear()
            items.addAll(tabs.filter { it.isPrivate == showingPrivate })
            notifyDataSetChanged()
        }

        fun indexOf(tab: BrowserTab): Int = items.indexOf(tab)

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TabViewHolder {
            val view = layoutInflater.inflate(R.layout.item_tab, parent, false)
            return TabViewHolder(view)
        }

        override fun onBindViewHolder(holder: TabViewHolder, position: Int) {
            holder.bind(items[position])
        }
    }

    private inner class TabViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val favicon: ImageView = itemView.findViewById(R.id.tab_favicon)
        private val title: TextView = itemView.findViewById(R.id.tab_title)
        private val thumbnail: ImageView = itemView.findViewById(R.id.tab_thumbnail)
        private val close: ImageButton = itemView.findViewById(R.id.tab_close)
        private val thumbnailMatrix = Matrix()

        init {
            thumbnail.scaleType = ImageView.ScaleType.MATRIX
            thumbnail.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                fitThumbnail()
            }
        }

        private fun fitThumbnail() {
            val drawable = thumbnail.drawable ?: return
            val viewWidth = thumbnail.width.toFloat()
            val viewHeight = thumbnail.height.toFloat()
            val bitmapWidth = drawable.intrinsicWidth.toFloat()
            val bitmapHeight = drawable.intrinsicHeight.toFloat()
            if (viewWidth <= 0f || viewHeight <= 0f || bitmapWidth <= 0f || bitmapHeight <= 0f) {
                return
            }
            val scale = maxOf(viewWidth / bitmapWidth, viewHeight / bitmapHeight)
            thumbnailMatrix.setScale(scale, scale)
            thumbnailMatrix.postTranslate((viewWidth - bitmapWidth * scale) / 2f, 0f)
            thumbnail.imageMatrix = thumbnailMatrix
        }

        fun bind(tab: BrowserTab) {
            val displayTitle = if (tab.isHome) {
                getString(R.string.home_tab_title)
            } else {
                tab.title.ifBlank { tab.url }.ifBlank {
                    getString(R.string.untitled_page)
                }
            }
            title.text = displayTitle
            itemView.setBackgroundResource(
                when {
                    tab === currentTab -> R.drawable.bg_tab_card_active
                    tab.isPrivate -> R.drawable.bg_tab_card
                    else -> R.drawable.bg_glass_card
                },
            )
            val thumb = tab.thumbnail
            if (thumb != null) {
                thumbnail.setImageBitmap(thumb)
                fitThumbnail()
            } else {
                thumbnail.setImageDrawable(null)
            }
            if (tab.isHome) {
                favicon.tag = ""
                favicon.setImageResource(R.drawable.ic_home)
            } else {
                FaviconLoader.load(favicon, tab.url, tab.isPrivate, R.drawable.ic_globe)
            }
            itemView.setOnClickListener {
                selectTabFromTray(tab)
            }
            close.setOnClickListener { closeTab(tab) }
        }
    }

    // --- Persistence ------------------------------------------------------

    private fun schedulePersist() {
        persistHandler.removeCallbacks(persistRunnable)
        persistHandler.postDelayed(persistRunnable, PERSIST_DELAY_MS)
    }

    /** Drops the restored session when "When opened" is set to the home page. */
    private fun clearStoredTabs() {
        prefs.edit()
            .remove(KEY_TABS)
            .remove(KEY_SELECTED_TAB)
            .apply()
        ThumbnailStore.deleteAll(cacheDir)
    }

    /**
     * Writes the normal tabs to disk. Private tabs are left out on purpose:
     * nothing about them (URL, title, session state) is ever persisted.
     */
    private fun persistTabs() {
        persistHandler.removeCallbacks(persistRunnable)
        if (!this::prefs.isInitialized) {
            return
        }
        val normalTabs = tabs.filter { !it.isPrivate }
        val normalIds = normalTabs.map { it.id }.toSet()
        val saved = normalTabs.map { tab ->
            SavedTab(
                id = tab.id,
                url = if (tab.isHome) "" else tab.url,
                title = if (tab.isHome) "" else tab.title,
                state = if (tab.isHome) null else tab.sessionState,
                openerId = tab.openerId?.takeIf { it in normalIds },
                openedFromLink = tab.openedFromLink,
                lastUsed = tab.lastUsed,
            )
        }
        val selectedId = currentTab?.takeIf { !it.isPrivate }?.id ?: -1L
        prefs.edit()
            .putString(KEY_TABS, TabStorage.encode(saved))
            .putLong(KEY_SELECTED_TAB, selectedId)
            .apply()
    }

    // --- Navigation -------------------------------------------------------

    /**
     * Back goes back in the page first. Once the page history is exhausted it
     * returns to the native home page. On the home page it closes the tab when
     * another one is left, and leaves the app when this was the last tab.
     */
    private fun handleBack() {
        if (panelState != PanelState.HIDDEN) {
            hideTabPanel()
            return
        }
        if (pageReveal != null) {
            return
        }
        val tab = currentTab
        if (tab == null) {
            exitApp()
            return
        }
        if (tab.isHome) {
            if (tabs.size > 1) {
                closeTab(tab)
            } else {
                exitApp()
            }
            return
        }
        if (findBar.visibility == View.VISIBLE) {
            hideFindBar()
            return
        }
        tab.session.processBackPressed().accept { handled ->
            if (handled == true) {
                return@accept
            }
            if (tab.closed || tab !== currentTab || tabs.none { it === tab }) {
                return@accept
            }
            if (tab.canGoBack) {
                tab.session.goBack()
                return@accept
            }
            // The page history is exhausted: go back to the native home page.
            goHome(tab)
        }
    }

    private fun setupAddressInput(input: EditText) {
        input.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                input.selectAll()
            } else if (input === homeSearch) {
                hideHomeSuggestions()
            }
        }
        input.setOnEditorActionListener { _, actionId, event ->
            val enterPressed = event != null &&
                event.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || enterPressed) {
                navigate(input.text.toString())
                true
            } else {
                false
            }
        }
    }

    private fun navigate(rawInput: String) {
        val tab = currentTab ?: return
        val uri = UrlUtils.toUri(rawInput, currentSearchEngine())
        addressBar.clearFocus()
        homeSearch.clearFocus()
        hideHomeSuggestions()
        hideKeyboard()
        if (uri.isNotEmpty()) {
            loadUri(tab, uri)
        }
    }

    private fun revokePermissions(tab: BrowserTab) {
        if (!settings.autoRevokePermissions) {
            return
        }
        val host = Uri.parse(tab.url).host ?: return
        SitePermissionStore.normalizeOrigin(tab.url)?.let(sitePermissions::removeOrigin)
        try {
            runtime.storageController.clearDataFromHost(
                host,
                ClearDataType.SITE_SETTINGS.geckoFlags,
            )
        } catch (_: Exception) {
        }
    }

    private fun ensureSessionOpen(tab: BrowserTab) {
        if (!tab.session.isOpen) {
            tab.session.open(runtime)
        }
    }

    private fun loadUri(tab: BrowserTab, rawUri: String) {
        val uri = UrlUtils.stripTrackingParams(rawUri)
        val wasHome = tab.isHome
        if (wasHome) {
            tab.isHome = false
            tab.title = ""
            tab.sessionState = null
            tab.canGoBack = false
            tab.canGoForward = false
            tab.thumbnail = null
            if (!tab.isPrivate) {
                ThumbnailStore.delete(ThumbnailStore.fileFor(cacheDir, tab.id))
            }
        }
        tab.url = uri
        ensureSessionOpen(tab)
        if (geckoView.session !== tab.session) {
            geckoView.coverUntilFirstPaint(ContextCompat.getColor(this, R.color.chrome_bg))
            geckoView.setSession(tab.session)
        }
        tab.session.loadUri(uri)
        if (tab === currentTab) {
            syncExtensionActiveTab(tab)
            refreshChrome()
            refreshTabsUi()
        }
        schedulePersist()
    }

    private fun goHome() {
        val tab = currentTab ?: return
        if (tab.isHome || pageReveal != null) {
            return
        }
        goHome(tab)
    }

    /**
     * Drops the page and its history for [tab] and shows the native home page
     * again. The old GeckoSession is replaced by an unopened one, so nothing is
     * loaded and no network request is made while the home page is visible.
     */
    private fun goHome(tab: BrowserTab) {
        if (tab.isHome) {
            return
        }
        if (tab === currentTab && findBar.visibility == View.VISIBLE) {
            hideFindBar()
        }
        if (geckoView.session === tab.session) {
            geckoView.releaseSession()
        }
        val oldSession = tab.session
        tab.session = createSession(tab.isPrivate)
        attachDelegates(tab)
        tab.historyTracker.reset()
        tab.isHome = true
        tab.url = ""
        tab.title = ""
        tab.sessionState = null
        tab.canGoBack = false
        tab.canGoForward = false
        tab.thumbnail = null
        if (!tab.isPrivate) {
            ThumbnailStore.delete(ThumbnailStore.fileFor(cacheDir, tab.id))
        }
        if (extensionActiveSession === oldSession) {
            extensionActiveSession = null
            extensions.setTabActive(oldSession, false)
        }
        revokePermissions(tab)
        oldSession.close()
        if (tab === currentTab) {
            addressBar.clearFocus()
            homeSearch.clearFocus()
            hideKeyboard()
            progressBar.visibility = View.INVISIBLE
            refreshChrome()
            refreshTabsUi()
        }
        schedulePersist()
    }

    private fun showBrowserMenu(anchor: View) {
        browserMenu?.dismiss()
        contextMenu?.dismiss()
        val menu = BrowserMenu(
            context = this,
            callbacks = object : BrowserMenu.Callbacks {
                override fun onBack() {
                    currentTab?.takeIf { !it.isHome && it.canGoBack }?.session?.goBack()
                }

                override fun onForward() {
                    currentTab?.takeIf { !it.isHome && it.canGoForward }?.session?.goForward()
                }

                override fun onToggleBookmark() {
                    toggleCurrentBookmark()
                }

                override fun onReloadOrStop() {
                    val tab = currentTab?.takeIf { !it.isHome } ?: return
                    if (tab.loading) {
                        tab.session.stop()
                        tab.loading = false
                    } else {
                        tab.session.reload()
                    }
                }

                override fun onNewTab() {
                    openNewTab(isPrivate = false)
                }

                override fun onNewPrivateTab() {
                    openNewTab(isPrivate = true)
                }

                override fun onOpenHistory() {
                    openLibrary(LibraryActivity.MODE_HISTORY)
                }

                override fun onOpenBookmarks() {
                    openLibrary(LibraryActivity.MODE_BOOKMARKS)
                }

                override fun onOpenDownloads() {
                    openLibrary(LibraryActivity.MODE_DOWNLOADS)
                }

                override fun onOpenExtensions() {
                    openExtensions()
                }

                override fun onFindInPage() {
                    showFindBar()
                }

                override fun onToggleDesktopSite() {
                    toggleDesktopSite()
                }

                override fun onCopyLink() {
                    copyCurrentPage()
                }

                override fun onShare() {
                    shareCurrentPage()
                }

                override fun onOpenSettings() {
                    openSettings()
                }
            },
            onDismissed = {
                browserMenu = null
            },
        )
        browserMenu = menu
        menu.show(anchor, menuState())
    }

    private fun menuState(): BrowserMenu.State {
        val page = currentTab?.takeIf { !it.isHome }
        return BrowserMenu.State(
            hasPage = page != null,
            canGoBack = page?.canGoBack == true,
            canGoForward = page?.canGoForward == true,
            bookmarked = page != null && bookmarks.contains(page.url),
            loading = page?.loading == true,
            desktopSite = page != null &&
                page.session.settings.viewportMode == GeckoSessionSettings.VIEWPORT_MODE_DESKTOP,
        )
    }

    private fun refreshBrowserMenuState() {
        val menu = browserMenu ?: return
        menu.updateState(menuState())
    }

    private fun toggleCurrentBookmark() {
        val tab = currentTab?.takeIf { !it.isHome } ?: return
        if (tab.url.isEmpty()) {
            return
        }
        val added = bookmarks.toggle(tab.url, tab.title.ifBlank { tab.url })
        Toast.makeText(
            this,
            if (added) R.string.bookmark_added else R.string.bookmark_removed,
            Toast.LENGTH_SHORT,
        ).show()
        refreshBrowserMenuState()
    }

    private fun toggleDesktopSite() {
        val tab = currentTab?.takeIf { !it.isHome } ?: return
        val settings = tab.session.settings
        val desktop = settings.viewportMode == GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
        val next = !desktop
        settings.userAgentMode = if (next) {
            GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
        } else {
            GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        }
        settings.viewportMode = if (next) {
            GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
        } else {
            GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        }
        tab.session.reload()
        Toast.makeText(
            this,
            if (next) R.string.desktop_site_on else R.string.desktop_site_off,
            Toast.LENGTH_SHORT,
        ).show()
        refreshBrowserMenuState()
    }

    private fun shareCurrentPage() {
        val tab = currentTab?.takeIf { !it.isHome && it.url.isNotEmpty() } ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, tab.title)
            putExtra(Intent.EXTRA_TEXT, UrlUtils.stripTrackingParams(tab.url))
        }
        startActivity(Intent.createChooser(send, getString(R.string.share_via)))
    }

    private fun copyCurrentPage() {
        val tab = currentTab?.takeIf { !it.isHome && it.url.isNotEmpty() } ?: return
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(
            ClipData.newPlainText(
                getString(R.string.copy_link),
                UrlUtils.stripTrackingParams(tab.url),
            ),
        )
        Toast.makeText(this, R.string.link_copied, Toast.LENGTH_SHORT).show()
    }

    private fun currentSearchEngine(): SearchEngine = settings.searchEngine

    private fun updateSearchEngineButtons() {
        val engine = currentSearchEngine()
        val description = getString(R.string.search_engine_set, engine.label(this))
        for (button in listOf(addressSearchEngine, homeSearchEngine)) {
            button.contentDescription = description
            val iconRes = engine.iconRes
            if (iconRes != null) {
                button.tag = ""
                button.setImageResource(iconRes)
            } else {
                FaviconLoader.load(
                    button,
                    engine.searchUrl,
                    false,
                    R.drawable.ic_globe,
                    monochrome = true,
                )
            }
            button.imageTintList = ContextCompat.getColorStateList(this, R.color.icon_tint)
        }
        if (engine.isCustom) {
            root.post { runtime }
        }
    }

    private fun showSearchEngineMenu(anchor: View, input: EditText) {
        searchEngineMenu?.let {
            searchEngineMenu = null
            it.dismiss()
        }
        val hadFocus = input.hasFocus()
        val selectionStart = input.selectionStart.coerceAtLeast(0)
        val selectionEnd = input.selectionEnd.coerceAtLeast(0)
        var menuRef: SearchEngineMenu? = null
        val menu = SearchEngineMenu(
            context = this,
            onSelected = { engine ->
                settings.searchEngine = engine
                updateSearchEngineButtons()
            },
            onDismissed = {
                if (searchEngineMenu === menuRef) {
                    searchEngineMenu = null
                    if (hadFocus) {
                        input.post {
                            if (isFinishing || isDestroyed || !input.isShown) {
                                return@post
                            }
                            input.requestFocus()
                            val length = input.text.length
                            input.setSelection(
                                selectionStart.coerceIn(0, length),
                                selectionEnd.coerceIn(0, length),
                            )
                            getSystemService(InputMethodManager::class.java)
                                ?.showSoftInput(input, 0)
                        }
                    }
                }
            },
        )
        menuRef = menu
        searchEngineMenu = menu
        val engines = settings.searchEngines
        if (engines.any { it.isCustom }) {
            root.post { runtime }
        }
        menu.show(anchor, engines, currentSearchEngine())
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun openExtensions() {
        // The extensions page starts Gecko anyway; make sure it also has an
        // active tab so browser action popups can resolve even from home.
        currentTab?.let { syncExtensionActiveTab(it, openHomeSession = true) }
        extensionsLauncher.launch(Intent(this, ExtensionsActivity::class.java))
    }

    /**
     * Extension option pages are normal pages, so they never open in a private
     * tab: if the current tab is private, a fresh normal tab takes the URL.
     */
    private fun openExtensionOptions(url: String) {
        val tab = currentTab
        if (tab != null && !tab.isPrivate) {
            loadUri(tab, url)
            return
        }
        val newTab = buildTab(isPrivate = false, openedFromLink = true, openerId = tab?.id)
        tabs.add(newTab)
        selectTab(newTab)
        loadUri(newTab, url)
        refreshTabsUi()
    }

    // --- External links ---------------------------------------------------

    private fun launchExternalLink(uri: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.settings_open_in_app_no_app, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.settings_open_in_app_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmExternalLink(uri: String) {
        if (isFinishing || isDestroyed) {
            return
        }
        OxideDialog(this)
            .setTitle(R.string.settings_open_in_app_dialog_title)
            .setMessage(R.string.settings_open_in_app_dialog_message)
            .setNegativeButton(android.R.string.cancel)
            .setPositiveButton(R.string.settings_open_in_app_open) {
                launchExternalLink(uri)
            }
            .show()
    }

    private fun openLibrary(mode: String) {
        val intent = Intent(this, LibraryActivity::class.java)
            .putExtra(LibraryActivity.EXTRA_MODE, mode)
        libraryLauncher.launch(intent)
    }

    private fun isWebUrl(url: String): Boolean {
        val scheme = ExternalLinks.schemeOf(url) ?: return false
        return scheme == "http" || scheme == "https"
    }

    // --- Find in page -----------------------------------------------------

    private fun setupFindBar() {
        findViewById<View>(R.id.find_close).setOnClickListener { hideFindBar() }
        findPrevious.setOnClickListener {
            performFind(findInput.text.toString(), backward = true)
        }
        findNext.setOnClickListener {
            performFind(findInput.text.toString(), backward = false)
        }
        findInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                if (findBar.visibility != View.VISIBLE) {
                    return
                }
                val query = s?.toString().orEmpty()
                if (query.isEmpty()) {
                    findCount.text = ""
                    currentTab?.takeIf { !it.isHome }?.session?.finder?.clear()
                } else {
                    performFind(query, backward = false)
                }
            }
        })
        findInput.setOnEditorActionListener { _, actionId, event ->
            val enterPressed = event != null &&
                event.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enterPressed) {
                performFind(findInput.text.toString(), backward = false)
                true
            } else {
                false
            }
        }
    }

    private fun showFindBar() {
        val tab = currentTab?.takeIf { !it.isHome } ?: return
        findBar.visibility = View.VISIBLE
        val query = findInput.text.toString()
        if (query.isNotEmpty()) {
            performFind(query, backward = false)
        }
        findInput.post {
            findInput.requestFocus()
            findInput.selectAll()
            getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(findInput, 0)
        }
        refreshBrowserMenuState()
    }

    private fun hideFindBar() {
        if (findBar.visibility != View.VISIBLE) {
            return
        }
        findBar.visibility = View.GONE
        findInput.clearFocus()
        findInput.setText("")
        findCount.text = ""
        currentTab?.takeIf { !it.isHome }?.session?.finder?.clear()
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(findInput.windowToken, 0)
    }

    private fun performFind(query: String, backward: Boolean) {
        if (query.isEmpty()) {
            findCount.text = ""
            return
        }
        val tab = currentTab?.takeIf { !it.isHome } ?: return
        try {
            val finder = tab.session.finder
            finder.displayFlags = GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL
            val flags = if (backward) {
                GeckoSession.FINDER_FIND_BACKWARDS
            } else {
                GeckoSession.FINDER_FIND_FORWARD
            }
            finder.find(query, flags).accept(
                { result ->
                    if (findBar.visibility != View.VISIBLE ||
                        findInput.text.toString() != query
                    ) {
                        return@accept
                    }
                    findCount.text = when {
                        result == null -> ""
                        !result.found -> getString(R.string.find_no_results)
                        else -> {
                            val total = if (result.total > 0) result.total else result.current
                            getString(R.string.find_result_count, result.current, total)
                        }
                    }
                },
                {
                    if (findInput.text.toString() == query) {
                        findCount.text = ""
                    }
                },
            )
        } catch (_: Exception) {
            findCount.text = ""
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(addressBar.windowToken, 0)
    }

    /**
     * Hides the IME and moves focus to the root before running [action], so a
     * PopupWindow or sheet does not open while the keyboard is still sliding
     * out and the keyboard does not return when the popup is dismissed.
     */
    private fun hideImeThen(action: () -> Unit) {
        val hadIme = imeVisible ||
            ViewCompat.getRootWindowInsets(root)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (hadIme) {
            pendingAfterIme = action
            pendingAfterImeTimeout?.let(uiHandler::removeCallbacks)
            val timeout = Runnable { runPendingAfterIme() }
            pendingAfterImeTimeout = timeout
            uiHandler.postDelayed(timeout, IME_HIDE_TIMEOUT_MS)
        }
        WindowCompat.getInsetsController(window, root).hide(WindowInsetsCompat.Type.ime())
        root.clearFocus()
        root.requestFocus()
        if (!hadIme) {
            action()
        }
    }

    private fun runPendingAfterIme() {
        val action = pendingAfterIme ?: return
        pendingAfterIme = null
        pendingAfterImeTimeout?.let(uiHandler::removeCallbacks)
        pendingAfterImeTimeout = null
        uiHandler.post(action)
    }

    private fun exitApp() {
        persistTabs()
        backCallback.isEnabled = false
        onBackPressedDispatcher.onBackPressed()
        backCallback.isEnabled = true
    }

    /**
     * The single full-screen gradient has to reach under the system bars, so
     * the app draws edge to edge everywhere and the toolbar and page make room
     * for the system bars and the keyboard through insets.
     */
    private fun applyEdgeToEdgeInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        val horizontal = resources.getDimensionPixelSize(R.dimen.toolbar_edge)
        val vertical = resources.getDimensionPixelSize(R.dimen.toolbar_padding_v)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            imeVisible = ime.bottom > 0
            if (!imeVisible) {
                runPendingAfterIme()
            }

            val bottomInset = maxOf(bars.bottom, ime.bottom)
            toolbar.updatePadding(
                left = horizontal + bars.left,
                top = vertical + bars.top,
                right = horizontal + bars.right,
                bottom = vertical,
            )
            chrome.updatePadding(bottom = bottomInset)
            content.updatePadding(left = bars.left, right = bars.right)
            tabPanel.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = bottomInset,
            )
            insets
        }
    }

    private companion object {
        const val PREFS_NAME = "oxide_tabs"
        const val KEY_TABS = "tabs"
        const val KEY_SELECTED_TAB = "selected_tab"
        const val PERSIST_DELAY_MS = 400L
        const val IME_HIDE_TIMEOUT_MS = 300L
        const val CLEAR_ON_EXIT_TIMEOUT_MS = 3000L
        const val TAB_TRANSITION_MS = 220L
        const val REVEAL_FADE_MS = 200L
        const val REVEAL_TIMEOUT_MS = 1400L
        const val GLASS_PRESSED_SCALE = 0.96f
        const val GLASS_PRESS_DURATION_MS = 150L
        const val GLASS_MAX_SUGGESTIONS = 5
        const val CONTEXT_FETCH_TIMEOUT_MS = 30_000L
        const val CONTEXT_IMAGE_BUFFER_SIZE = 16 * 1024
        const val CONTEXT_IMAGE_MAX_AGE_MS = 24 * 60 * 60 * 1000L
    }
}
