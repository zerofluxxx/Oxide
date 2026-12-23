package com.oxide.browser

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView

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
    val session: GeckoSession,
) {
    var url: String = ""
    var title: String = ""
    var sessionState: String? = null
    var canGoBack: Boolean = false
    var canGoForward: Boolean = false
}

class MainActivity : ComponentActivity() {

    private lateinit var root: View
    private lateinit var toolbar: View
    private lateinit var content: View
    private lateinit var addressBar: EditText
    private lateinit var backButton: ImageButton
    private lateinit var forwardButton: ImageButton
    private lateinit var reloadButton: ImageButton
    private lateinit var progressBar: ProgressBar
    private lateinit var geckoView: GeckoView
    private lateinit var tabCountButton: TextView
    private lateinit var privateBanner: TextView
    private lateinit var tabPanel: View
    private lateinit var tabPanelTitle: TextView
    private lateinit var tabList: ListView
    private lateinit var tabAdapter: TabAdapter

    private lateinit var runtime: GeckoRuntime
    private lateinit var prefs: SharedPreferences

    private val tabs = ArrayList<BrowserTab>()
    private var currentTab: BrowserTab? = null
    private var nextTabId = 1L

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

        root = findViewById(R.id.root)
        toolbar = findViewById(R.id.toolbar)
        content = findViewById(R.id.content)
        addressBar = findViewById(R.id.address_bar)
        backButton = findViewById(R.id.back)
        forwardButton = findViewById(R.id.forward)
        reloadButton = findViewById(R.id.reload)
        progressBar = findViewById(R.id.progress)
        geckoView = findViewById(R.id.geckoview)
        tabCountButton = findViewById(R.id.tab_count)
        privateBanner = findViewById(R.id.private_banner)
        tabPanel = findViewById(R.id.tab_panel)
        tabPanelTitle = findViewById(R.id.tab_panel_title)
        tabList = findViewById(R.id.tab_list)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            applyEdgeToEdgeInsets()
        }

        backButton.isEnabled = false
        forwardButton.isEnabled = false

        backButton.setOnClickListener { handleBack() }
        forwardButton.setOnClickListener { currentTab?.session?.goForward() }
        reloadButton.setOnClickListener { currentTab?.session?.reload() }
        tabCountButton.setOnClickListener { toggleTabPanel() }

        addressBar.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                addressBar.selectAll()
            }
        }
        addressBar.setOnEditorActionListener { _, actionId, event ->
            val enterPressed = event != null &&
                event.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || enterPressed) {
                navigate(addressBar.text.toString())
                true
            } else {
                false
            }
        }

        tabAdapter = TabAdapter()
        tabList.adapter = tabAdapter
        // Swallow touches so clicks do not fall through to the browser chrome.
        tabPanel.setOnClickListener { }

        findViewById<View>(R.id.close_tab_panel).setOnClickListener { hideTabPanel() }
        findViewById<View>(R.id.new_tab).setOnClickListener { openNewTab(isPrivate = false) }
        findViewById<View>(R.id.new_private_tab).setOnClickListener { openNewTab(isPrivate = true) }

        runtime = (application as OxideApplication).runtime

        restoreTabs()
        refreshChrome()
        refreshTabsUi()

        onBackPressedDispatcher.addCallback(this, backCallback)
    }

    override fun onStop() {
        persistTabs()
        super.onStop()
    }

    override fun onDestroy() {
        persistTabs()
        persistHandler.removeCallbacksAndMessages(null)
        if (this::geckoView.isInitialized) {
            geckoView.releaseSession()
        }
        for (tab in tabs) {
            tab.session.close()
        }
        tabs.clear()
        currentTab = null
        super.onDestroy()
    }

    // --- Tabs -------------------------------------------------------------

    private fun restoreTabs() {
        val savedTabs = TabStorage.decode(prefs.getString(KEY_TABS, null))
        val selectedId = prefs.getLong(KEY_SELECTED_TAB, -1L)

        if (savedTabs.isEmpty()) {
            val tab = buildTab(isPrivate = false, openedFromLink = false, openerId = null)
            tabs.add(tab)
            tab.session.open(runtime)
            selectTab(tab)
            tab.session.loadUri(UrlUtils.HOME_URL)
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
            attachDelegates(tab)
            tabs.add(tab)
            tab.session.open(runtime)

            val state = saved.state?.let { GeckoSession.SessionState.fromString(it) }
            if (state != null) {
                tab.session.restoreState(state)
            } else if (saved.url.isNotEmpty()) {
                tab.session.loadUri(saved.url)
            } else {
                tab.session.loadUri(UrlUtils.HOME_URL)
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
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(isPrivate)
            .suspendMediaWhenInactive(true)
            .build()
        return GeckoSession(settings)
    }

    private fun openNewTab(isPrivate: Boolean) {
        val parent = currentTab
        val tab = buildTab(isPrivate = isPrivate, openedFromLink = false, openerId = parent?.id)
        tab.session.open(runtime)
        tabs.add(tab)
        selectTab(tab)
        tab.session.loadUri(UrlUtils.HOME_URL)
        hideTabPanel()
        schedulePersist()
    }

    private fun selectTab(tab: BrowserTab) {
        if (tabs.none { it === tab }) {
            return
        }
        currentTab = tab
        geckoView.setSession(tab.session)
        addressBar.clearFocus()
        hideKeyboard()
        progressBar.visibility = View.INVISIBLE
        refreshChrome()
        refreshTabsUi()
        schedulePersist()
    }

    private fun closeTab(tab: BrowserTab) {
        val index = tabs.indexOf(tab)
        if (index < 0) {
            return
        }
        val wasCurrent = tab === currentTab
        val nextId = TabStorage.selectionAfterClose(tabs.map { it.id }, index, tab.openerId)
        tabs.removeAt(index)

        if (wasCurrent) {
            val next = tabs.firstOrNull { it.id == nextId }
            if (next != null) {
                selectTab(next)
            } else {
                currentTab = null
                geckoView.releaseSession()
            }
        }

        // Closing a tab always closes its GeckoSession.
        tab.session.close()

        refreshChrome()
        refreshTabsUi()
        schedulePersist()

        if (tabs.isEmpty()) {
            persistTabs()
            finish()
        }
    }

    private fun attachDelegates(tab: BrowserTab) {
        val session = tab.session

        session.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                if (tab !== currentTab) {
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
                if (tab === currentTab) {
                    progressBar.visibility = View.INVISIBLE
                }
            }

            override fun onSessionStateChange(session: GeckoSession, state: GeckoSession.SessionState) {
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
                tab.url = url.orEmpty()
                if (tab === currentTab && !addressBar.hasFocus()) {
                    addressBar.setText(tab.url)
                }
                if (!tab.isPrivate) {
                    schedulePersist()
                }
                if (tabPanel.visibility == View.VISIBLE) {
                    tabAdapter.notifyDataSetChanged()
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                tab.canGoBack = canGoBack
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                tab.canGoForward = canGoForward
                if (tab === currentTab) {
                    forwardButton.isEnabled = canGoForward
                }
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
                return handleNewSession(session, uri)
            }
        })

        // Workaround for Bug 1758212, as recommended by the GeckoView docs.
        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                tab.title = title.orEmpty()
                if (!tab.isPrivate) {
                    schedulePersist()
                }
                if (tabPanel.visibility == View.VISIBLE) {
                    tabAdapter.notifyDataSetChanged()
                }
            }

            override fun onCloseRequest(session: GeckoSession) {
                closeTab(tab)
            }
        })
    }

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
        tab.url = uri
        tabs.add(tab)
        selectTab(tab)
        tabAdapter.notifyDataSetChanged()
        schedulePersist()
        return GeckoResult.fromValue(tab.session)
    }

    // --- Tab panel --------------------------------------------------------

    private fun toggleTabPanel() {
        if (tabPanel.visibility == View.VISIBLE) {
            hideTabPanel()
        } else {
            showTabPanel()
        }
    }

    private fun showTabPanel() {
        addressBar.clearFocus()
        hideKeyboard()
        refreshTabsUi()
        tabPanel.visibility = View.VISIBLE
    }

    private fun hideTabPanel() {
        tabPanel.visibility = View.GONE
    }

    private fun refreshTabsUi() {
        tabCountButton.text = tabs.size.toString()
        tabCountButton.contentDescription = getString(R.string.tab_count_description, tabs.size)
        tabPanelTitle.text = getString(R.string.tab_panel_title, tabs.size)
        tabAdapter.notifyDataSetChanged()
    }

    private fun refreshChrome() {
        val tab = currentTab
        backButton.isEnabled = tab != null
        forwardButton.isEnabled = tab?.canGoForward == true
        reloadButton.isEnabled = tab != null

        val private = tab?.isPrivate == true
        privateBanner.visibility = if (private) View.VISIBLE else View.GONE
        addressBar.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (private) R.color.private_address_bar else R.color.address_bar_bg),
        )
        if (!addressBar.hasFocus()) {
            addressBar.setText(tab?.url.orEmpty())
        }
    }

    private inner class TabAdapter : BaseAdapter() {
        override fun getCount(): Int = tabs.size
        override fun getItem(position: Int): Any = tabs[position]
        override fun getItemId(position: Int): Long = tabs[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_tab, parent, false)
            val tab = tabs[position]

            val displayTitle = tab.title.ifBlank { tab.url }.ifBlank {
                getString(R.string.untitled_page)
            }
            view.findViewById<TextView>(R.id.tab_title).text = displayTitle
            view.findViewById<TextView>(R.id.tab_url).apply {
                text = tab.url
                visibility = if (tab.url.isNotEmpty() && tab.url != displayTitle) View.VISIBLE else View.GONE
            }
            view.findViewById<TextView>(R.id.tab_private_badge).visibility =
                if (tab.isPrivate) View.VISIBLE else View.GONE
            view.isActivated = tab === currentTab

            view.setOnClickListener {
                selectTab(tab)
                hideTabPanel()
            }
            view.findViewById<ImageButton>(R.id.tab_close).setOnClickListener { closeTab(tab) }
            return view
        }
    }

    // --- Persistence ------------------------------------------------------

    private fun schedulePersist() {
        persistHandler.removeCallbacks(persistRunnable)
        persistHandler.postDelayed(persistRunnable, PERSIST_DELAY_MS)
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
                url = tab.url,
                title = tab.title,
                state = tab.sessionState,
                openerId = tab.openerId?.takeIf { it in normalIds },
                openedFromLink = tab.openedFromLink,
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
     * Back goes back in the page first. Once the history is exhausted it
     * closes the tab when another one is left to go back to, and leaves the
     * app when this was the last tab.
     */
    private fun handleBack() {
        if (tabPanel.visibility == View.VISIBLE) {
            hideTabPanel()
            return
        }
        val tab = currentTab
        if (tab == null) {
            exitApp()
            return
        }
        tab.session.processBackPressed().accept { handled ->
            if (handled == true) {
                return@accept
            }
            if (tab.canGoBack) {
                tab.session.goBack()
                return@accept
            }
            if (tabs.size > 1) {
                closeTab(tab)
            } else {
                exitApp()
            }
        }
    }

    private fun navigate(rawInput: String) {
        val tab = currentTab ?: return
        val uri = UrlUtils.toUri(rawInput)
        if (uri.isNotEmpty()) {
            tab.session.loadUri(uri)
        }
        addressBar.clearFocus()
        hideKeyboard()
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(addressBar.windowToken, 0)
    }

    private fun exitApp() {
        persistTabs()
        backCallback.isEnabled = false
        onBackPressedDispatcher.onBackPressed()
        backCallback.isEnabled = true
    }

    /**
     * Android 15+ draws the app edge to edge whether we ask or not, so the
     * toolbar and page have to make room for the system bars and the keyboard.
     * Older devices still get the classic "fit system windows" layout.
     */
    private fun applyEdgeToEdgeInsets() {
        val horizontal = resources.getDimensionPixelSize(R.dimen.toolbar_padding_h)
        val vertical = resources.getDimensionPixelSize(R.dimen.toolbar_padding_v)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

            toolbar.updatePadding(
                left = horizontal + bars.left,
                top = vertical + bars.top,
                right = horizontal + bars.right,
                bottom = vertical,
            )
            content.updatePadding(left = bars.left, right = bars.right)
            tabPanel.updatePadding(left = bars.left, top = bars.top, right = bars.right)
            root.updatePadding(bottom = maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    private companion object {
        const val PREFS_NAME = "oxide_tabs"
        const val KEY_TABS = "tabs"
        const val KEY_SELECTED_TAB = "selected_tab"
        const val PERSIST_DELAY_MS = 400L
    }
}
