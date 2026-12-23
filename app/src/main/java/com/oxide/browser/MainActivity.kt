package com.oxide.browser

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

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

    private lateinit var session: GeckoSession
    private var canGoBack = false
    private var canGoForward = false

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onProgressChange(session: GeckoSession, progress: Int) {
            if (progress in 1..99) {
                progressBar.progress = progress
                progressBar.visibility = View.VISIBLE
            } else {
                progressBar.visibility = View.INVISIBLE
            }
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            progressBar.visibility = View.INVISIBLE
        }
    }

    private val navigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean,
        ) {
            if (url != null && !addressBar.hasFocus()) {
                addressBar.setText(url)
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            this@MainActivity.canGoBack = canGoBack
            backButton.isEnabled = canGoBack
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            this@MainActivity.canGoForward = canGoForward
            forwardButton.isEnabled = canGoForward
        }
    }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            session.processBackPressed().accept { handled ->
                if (handled == true) {
                    return@accept
                }
                if (canGoBack) {
                    session.goBack()
                    return@accept
                }
                // Nothing left to go back to: let the system finish the activity.
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        root = findViewById(R.id.root)
        toolbar = findViewById(R.id.toolbar)
        content = findViewById(R.id.content)
        addressBar = findViewById(R.id.address_bar)
        backButton = findViewById(R.id.back)
        forwardButton = findViewById(R.id.forward)
        reloadButton = findViewById(R.id.reload)
        progressBar = findViewById(R.id.progress)
        geckoView = findViewById(R.id.geckoview)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            applyEdgeToEdgeInsets()
        }

        backButton.isEnabled = false
        forwardButton.isEnabled = false

        backButton.setOnClickListener { session.goBack() }
        forwardButton.setOnClickListener { session.goForward() }
        reloadButton.setOnClickListener { session.reload() }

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

        val runtime = (application as OxideApplication).runtime
        session = GeckoSession()
        session.setProgressDelegate(progressDelegate)
        session.setNavigationDelegate(navigationDelegate)
        // Workaround for Bug 1758212, as recommended by the GeckoView docs.
        session.setContentDelegate(object : GeckoSession.ContentDelegate {})
        session.open(runtime)
        geckoView.setSession(session)

        if (savedInstanceState == null) {
            session.loadUri(UrlUtils.HOME_URL)
        }

        onBackPressedDispatcher.addCallback(this, backCallback)
    }

    override fun onDestroy() {
        if (this::session.isInitialized) {
            geckoView.releaseSession()
            session.close()
        }
        super.onDestroy()
    }

    private fun navigate(rawInput: String) {
        val uri = UrlUtils.toUri(rawInput)
        if (uri.isNotEmpty()) {
            session.loadUri(uri)
        }
        addressBar.clearFocus()
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(addressBar.windowToken, 0)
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
            root.updatePadding(bottom = maxOf(bars.bottom, ime.bottom))
            insets
        }
    }
}
