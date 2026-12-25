package com.oxide.browser

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView

/**
 * A Custom Tab: one disposable GeckoSession with a minimal toolbar, running in
 * the task of the app that launched it. Closing the activity closes the session.
 */
class CustomTabActivity : OxideActivity() {

    private lateinit var root: View
    private lateinit var toolbar: View
    private lateinit var content: View
    private lateinit var geckoView: GeckoView
    private lateinit var progress: ProgressBar
    private lateinit var closeButton: ImageButton
    private lateinit var menuButton: ImageButton
    private lateinit var securityIcon: ImageView
    private lateinit var titleView: TextView
    private lateinit var domainView: TextView

    private lateinit var session: GeckoSession
    private var canGoBack = false
    private var currentUrl = ""
    private var currentTitle = ""

    private val runtime: GeckoRuntime
        get() = (application as OxideApplication).runtime

    private val originPackage: String? by lazy {
        launchedFromPackage?.takeIf { it.isNotBlank() }
            ?: referrer?.takeIf { it.scheme == "android-app" }?.host
    }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (canGoBack) {
                session.goBack()
            } else {
                finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val viewIntent = intent
        if (viewIntent?.action != Intent.ACTION_VIEW) {
            finish()
            return
        }
        if (!hasSessionExtra(viewIntent)) {
            forwardToMainBrowser(viewIntent)
            return
        }
        val url = viewIntent.data?.toString().orEmpty()
        if (!isWebUrl(url)) {
            finish()
            return
        }

        setContentView(R.layout.activity_custom_tab)
        root = findViewById(R.id.custom_tab_root)
        toolbar = findViewById(R.id.custom_tab_toolbar)
        content = findViewById(R.id.custom_tab_content)
        geckoView = findViewById(R.id.custom_tab_gecko)
        progress = findViewById(R.id.custom_tab_progress)
        closeButton = findViewById(R.id.custom_tab_close)
        menuButton = findViewById(R.id.custom_tab_menu)
        securityIcon = findViewById(R.id.custom_tab_security)
        titleView = findViewById(R.id.custom_tab_title)
        domainView = findViewById(R.id.custom_tab_domain)

        applyToolbarColor(viewIntent)
        applyEdgeToEdgeInsets()
        closeButton.setOnClickListener { finish() }
        menuButton.setOnClickListener { showMenu() }
        onBackPressedDispatcher.addCallback(this, backCallback)

        currentUrl = url
        updateChrome()
        openSession()
        loadUrl(url)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!hasSessionExtra(intent)) {
            return
        }
        val url = intent.data?.toString().orEmpty()
        if (!isWebUrl(url)) {
            return
        }
        currentUrl = url
        currentTitle = ""
        updateChrome()
        if (::session.isInitialized) {
            loadUrl(url)
        }
    }

    override fun onDestroy() {
        if (this::geckoView.isInitialized) {
            geckoView.releaseSession()
        }
        if (this::session.isInitialized) {
            session.close()
        }
        super.onDestroy()
    }

    private fun openSession() {
        val settings = SettingsStore(this)
        session = GeckoSession(
            GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .suspendMediaWhenInactive(true)
                .useTrackingProtection(GeckoConfig.useTrackingProtection(settings))
                .build(),
        )
        attachDelegates()
        session.open(runtime)
        geckoView.setSession(session)
    }

    private fun attachDelegates() {
        session.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                progress.progress = 0
                progress.visibility = View.VISIBLE
            }

            override fun onProgressChange(session: GeckoSession, progressValue: Int) {
                if (progressValue in 1..99) {
                    progress.progress = progressValue
                    progress.visibility = View.VISIBLE
                } else {
                    progress.visibility = View.INVISIBLE
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                progress.visibility = View.INVISIBLE
            }
        })

        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                currentUrl = url.orEmpty()
                updateChrome()
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                this@CustomTabActivity.canGoBack = canGoBack
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> {
                if (!ExternalLinks.isExternal(request.uri)) {
                    return GeckoResult.allow()
                }
                // OAuth callbacks arrive as redirects to the app's deep link;
                // other background scheme launches are not allowed to leave.
                if (!request.hasUserGesture && !request.isRedirect) {
                    return GeckoResult.deny()
                }
                openDeepLink(request.uri)
                return GeckoResult.deny()
            }
        })

        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                currentTitle = title.orEmpty()
                updateChrome()
            }

            override fun onCloseRequest(session: GeckoSession) {
                finish()
            }
        })
    }

    private fun loadUrl(url: String) {
        currentUrl = url
        updateChrome()
        session.loadUri(url)
    }

    private fun updateChrome() {
        val host = Uri.parse(currentUrl).host.orEmpty()
        val secure = currentUrl.startsWith("https://", ignoreCase = true)
        securityIcon.setImageResource(if (secure) R.drawable.ic_lock else R.drawable.ic_globe)
        securityIcon.contentDescription = getString(
            if (secure) R.string.custom_tab_secure else R.string.custom_tab_insecure,
        )
        titleView.text = currentTitle.ifBlank { host.ifBlank { currentUrl } }
        domainView.text = host
    }

    private fun showMenu() {
        val popup = PopupMenu(this, menuButton)
        popup.menu.add(Menu.NONE, MENU_RELOAD, 0, R.string.action_reload)
        popup.menu.add(Menu.NONE, MENU_SHARE, 1, R.string.share)
        popup.menu.add(Menu.NONE, MENU_COPY_LINK, 2, R.string.copy_link)
        popup.menu.add(Menu.NONE, MENU_OPEN_IN_OXIDE, 3, R.string.custom_tab_open_in_oxide)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_RELOAD -> session.reload()
                MENU_SHARE -> sharePage()
                MENU_COPY_LINK -> copyLink()
                MENU_OPEN_IN_OXIDE -> openInOxide()
            }
            true
        }
        popup.show()
    }

    private fun sharePage() {
        if (currentUrl.isEmpty()) {
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, currentTitle)
            putExtra(Intent.EXTRA_TEXT, currentUrl)
        }
        startActivity(Intent.createChooser(send, getString(R.string.share_via)))
    }

    private fun copyLink() {
        if (currentUrl.isEmpty()) {
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("link", currentUrl))
        Toast.makeText(this, R.string.link_copied, Toast.LENGTH_SHORT).show()
    }

    private fun openInOxide() {
        if (currentUrl.isEmpty()) {
            return
        }
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.parse(currentUrl)
            },
        )
        finish()
    }

    private fun openDeepLink(uri: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val origin = originPackage
        if (origin != null && origin != packageName) {
            if (tryStart(Intent(intent).setPackage(origin))) {
                finish()
                return
            }
        }
        if (origin == packageName) {
            finish()
            return
        }
        if (tryStart(intent)) {
            finish()
        } else {
            Toast.makeText(this, R.string.settings_open_in_app_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    private fun tryStart(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun forwardToMainBrowser(viewIntent: Intent) {
        startActivity(Intent(viewIntent).setClass(this, MainActivity::class.java))
        finish()
    }

    private fun applyToolbarColor(viewIntent: Intent) {
        val fallback = ContextCompat.getColor(this, R.color.chrome_bg)
        val color = viewIntent.getIntExtra(EXTRA_TOOLBAR_COLOR, fallback)
        toolbar.setBackgroundColor(color)
        val lightToolbar = ColorUtils.calculateLuminance(color) > 0.5
        val contentColor = if (lightToolbar) Color.BLACK else Color.WHITE
        val tint = ColorStateList.valueOf(contentColor)
        closeButton.imageTintList = tint
        menuButton.imageTintList = tint
        securityIcon.imageTintList = tint
        titleView.setTextColor(contentColor)
        domainView.setTextColor(ColorUtils.setAlphaComponent(contentColor, 0xB3))
        WindowCompat.getInsetsController(window, window.decorView)
            .isAppearanceLightStatusBars = lightToolbar
    }

    private fun applyEdgeToEdgeInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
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
            toolbar.updatePadding(
                left = horizontal + bars.left,
                top = vertical + bars.top,
                right = horizontal + bars.right,
                bottom = vertical,
            )
            content.updatePadding(
                left = bars.left,
                right = bars.right,
                bottom = maxOf(bars.bottom, ime.bottom),
            )
            insets
        }
    }

    private fun hasSessionExtra(viewIntent: Intent): Boolean =
        viewIntent.hasExtra(EXTRA_SESSION) || viewIntent.hasExtra(EXTRA_SESSION_ID)

    private fun isWebUrl(url: String): Boolean {
        val scheme = ExternalLinks.schemeOf(url) ?: return false
        return scheme == "http" || scheme == "https"
    }

    private companion object {
        const val EXTRA_SESSION = "android.support.customtabs.extra.SESSION"
        const val EXTRA_SESSION_ID = "android.support.customtabs.extra.SESSION_ID"
        const val EXTRA_TOOLBAR_COLOR = "android.support.customtabs.extra.TOOLBAR_COLOR"
        const val MENU_RELOAD = 1
        const val MENU_SHARE = 2
        const val MENU_COPY_LINK = 3
        const val MENU_OPEN_IN_OXIDE = 4
    }
}
