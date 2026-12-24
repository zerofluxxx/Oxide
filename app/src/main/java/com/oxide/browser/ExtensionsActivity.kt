package com.oxide.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.animation.ValueAnimator
import android.view.animation.PathInterpolator
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.Image
import org.mozilla.geckoview.WebExtension
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Lists installed WebExtensions, installs uBlock Origin from AMO, and hosts the
 * GeckoView permission prompts and extension popups.
 *
 * The rows are built in code like [SettingsActivity] so they pick up the app's
 * dark palette, strings and switches without a separate RecyclerView adapter.
 */
class ExtensionsActivity : OxideActivity(), ExtensionManager.PromptHost, ExtensionManager.PopupHost {

    private lateinit var manager: ExtensionManager
    private lateinit var root: View
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var loading: ProgressBar

    private var installErrorRes: Int? = null
    private var activePrompt: PromptSession? = null
    private var popupDialog: Dialog? = null
    private var popupSession: GeckoSession? = null
    private var popupView: GeckoView? = null

    private var storeMode = false
    private val storeAddons = ArrayList<StoreAddon>()
    private var storeQuery = ""
    private var storeLoading = false
    private var storeError = false
    private var storeRequestId = 0
    private var installingStoreGuid: String? = null
    private var storeResetScroll = false
    private val fastOutSlowIn = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val storeExecutor = Executors.newFixedThreadPool(2)
    private val iconExecutor = Executors.newFixedThreadPool(2)
    private val iconHandler = Handler(Looper.getMainLooper())
    private val storeIcons = object : LruCache<String, Bitmap>(2048) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    private val observer = ExtensionManager.Observer { render() }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            handleBack()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Oxide_Settings)
        super.onCreate(savedInstanceState)
        manager = (application as OxideApplication).extensions
        setContentView(R.layout.activity_extensions)

        root = findViewById(R.id.extensions_root)
        scroll = findViewById(R.id.extensions_scroll)
        content = findViewById(R.id.extensions_content)
        loading = findViewById(R.id.extensions_loading)

        findViewById<View>(R.id.extensions_back).setOnClickListener {
            handleBack()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            applyEdgeToEdgeInsets()
        }

        applyOpenTransition()
        onBackPressedDispatcher.addCallback(this, backCallback)
        render()
    }

    override fun onStart() {
        super.onStart()
        manager.setPromptHost(this)
        manager.setPopupHost(this)
        manager.addObserver(observer)
        manager.refresh()
        manager.reassertActiveTab()
        render()
    }

    override fun onStop() {
        cancelActivePrompt()
        dismissPopup()
        manager.removeObserver(observer)
        manager.clearPromptHost(this)
        manager.clearPopupHost(this)
        super.onStop()
    }

    override fun onDestroy() {
        cancelActivePrompt()
        dismissPopup()
        manager.removeObserver(observer)
        manager.clearPromptHost(this)
        manager.clearPopupHost(this)
        storeExecutor.shutdownNow()
        iconExecutor.shutdownNow()
        super.onDestroy()
    }

    // --- Extension list ---------------------------------------------------

    private fun render() {
        if (!::content.isInitialized) {
            return
        }
        val scrollY = scroll.scrollY
        content.removeAllViews()
        findViewById<TextView>(R.id.extensions_title).setText(
            if (storeMode) R.string.extensions_store_title else R.string.extensions_title,
        )
        if (storeMode) {
            loading.visibility = View.GONE
            renderStore()
            if (storeResetScroll) {
                storeResetScroll = false
                scroll.scrollTo(0, 0)
            } else if (scrollY > 0) {
                scroll.post { scroll.scrollTo(0, scrollY) }
            }
            return
        }
        if (!manager.loaded) {
            loading.visibility = View.VISIBLE
            return
        }
        loading.visibility = View.GONE

        val extensions = manager.installedExtensions()
            .filter { !it.isBuiltIn }
            .sortedBy { (it.metaData.name ?: it.id).lowercase() }

        content.addView(sectionHeader(R.string.extensions_section_installed))
        if (extensions.isEmpty()) {
            content.addView(emptyState())
        } else {
            for (extension in extensions) {
                content.addView(buildExtensionCard(extension))
            }
        }

        content.addView(sectionHeader(R.string.extensions_section_store))
        content.addView(buildStoreEntryCard())

        if (extensions.none { it.id == ExtensionDefaults.UBLOCK_ORIGIN_ID }) {
            content.addView(sectionHeader(R.string.extensions_section_install))
            content.addView(buildUblockCard())
        }

        if (scrollY > 0) {
            scroll.post { scroll.scrollTo(0, scrollY) }
        }
    }

    private fun handleBack() {
        if (storeMode) {
            closeStore()
        } else {
            finishWithTransition()
        }
    }

    // --- Extension store --------------------------------------------------

    private fun buildStoreEntryCard(): View {
        val card = card()
        val row = baseRow(clickable = true)
        row.addView(
            textColumn(
                R.string.extensions_store_browse,
                getString(R.string.extensions_store_summary),
                color(R.color.text_secondary),
            ),
        )
        val chevron = ImageView(this)
        chevron.setImageResource(R.drawable.ic_chevron_right)
        chevron.imageTintList = ColorStateList.valueOf(color(R.color.text_secondary))
        chevron.scaleType = ImageView.ScaleType.CENTER_INSIDE
        chevron.layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
            marginStart = dp(8)
        }
        row.addView(chevron)
        row.setOnClickListener { openStore() }
        card.addView(row)
        return card
    }

    private fun openStore() {
        resetStore()
        storeMode = true
        storeResetScroll = true
        loadStore("")
        animateContentTransition(forward = true)
    }

    private fun closeStore() {
        storeMode = false
        resetStore()
        storeResetScroll = true
        render()
        animateContentTransition(forward = false)
    }

    private fun resetStore() {
        storeQuery = ""
        storeAddons.clear()
        storeLoading = false
        storeError = false
        storeRequestId++
    }

    private fun animateContentTransition(forward: Boolean) {
        if (!animationsEnabled() || !content.isLaidOut) {
            return
        }
        content.animate().cancel()
        content.alpha = 0f
        content.translationX = (if (forward) 1f else -1f) * dp(20)
        content.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(220L)
            .setInterpolator(fastOutSlowIn)
            .start()
    }

    private fun animateStoreResults() {
        if (!animationsEnabled()) {
            return
        }
        for (index in 1 until content.childCount) {
            val child = content.getChildAt(index)
            child.alpha = 0f
            child.translationY = dp(12).toFloat()
            child.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(((index - 1) * 24L).coerceAtMost(180L))
                .setDuration(220L)
                .setInterpolator(fastOutSlowIn)
                .start()
        }
    }

    private fun renderStore() {
        content.addView(buildStoreSearchRow())
        if (storeLoading) {
            content.addView(storeMessage(R.string.extensions_store_loading, color(R.color.text_secondary)))
            return
        }
        if (storeError) {
            content.addView(storeMessage(R.string.extensions_store_error, color(R.color.danger)))
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.setPadding(dp(16), 0, dp(16), dp(8))
            row.addView(
                actionButton(R.string.extensions_store_retry, destructive = false) {
                    loadStore(storeQuery)
                },
            )
            content.addView(row)
            return
        }
        if (storeAddons.isEmpty()) {
            content.addView(storeMessage(R.string.extensions_store_empty, color(R.color.text_secondary)))
            return
        }
        for (addon in storeAddons) {
            content.addView(buildStoreCard(addon))
        }
    }

    private fun buildStoreSearchRow(): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = ContextCompat.getDrawable(this, R.drawable.bg_home_search)
        row.setPadding(dp(14), 0, dp(4), 0)
        row.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(48),
        ).apply {
            setMargins(dp(16), dp(12), dp(16), dp(8))
        }

        val input = EditText(this)
        input.hint = getString(R.string.extensions_store_search_hint)
        input.setText(storeQuery)
        input.setTextColor(color(R.color.text_primary))
        input.setHintTextColor(color(R.color.text_secondary))
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        input.background = null
        input.setSingleLine(true)
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.imeOptions = EditorInfo.IME_ACTION_SEARCH
        input.layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.MATCH_PARENT,
            1f,
        )
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                loadStore(input.text.toString())
                true
            } else {
                false
            }
        }
        row.addView(input)

        val search = ImageView(this)
        search.setImageResource(R.drawable.ic_search)
        search.imageTintList = ColorStateList.valueOf(color(R.color.accent))
        search.scaleType = ImageView.ScaleType.CENTER_INSIDE
        search.setPadding(dp(10), dp(10), dp(10), dp(10))
        search.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        search.contentDescription = getString(R.string.extensions_store_search)
        search.isClickable = true
        search.isFocusable = true
        search.setOnClickListener { loadStore(input.text.toString()) }
        row.addView(search)
        return row
    }

    private fun storeMessage(textRes: Int, textColor: Int): TextView {
        val message = TextView(this)
        message.setText(textRes)
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        message.setTextColor(textColor)
        message.gravity = Gravity.CENTER
        message.setPadding(dp(16), dp(28), dp(16), dp(16))
        return message
    }

    private fun buildStoreCard(addon: StoreAddon): View {
        val card = card()
        card.isClickable = true
        card.isFocusable = true
        val ripple = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
        if (ripple.resourceId != 0) {
            card.foreground = ContextCompat.getDrawable(this, ripple.resourceId)
        }
        card.setOnClickListener { showStoreAddonInfo(addon) }
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(16), dp(12), dp(16), dp(12))

        val icon = ImageView(this)
        icon.setImageResource(R.drawable.ic_extension)
        icon.imageTintList = ColorStateList.valueOf(color(R.color.text_secondary))
        icon.scaleType = ImageView.ScaleType.CENTER_INSIDE
        icon.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        loadStoreIcon(addon.iconUrl, icon)
        top.addView(icon)

        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f,
        ).apply {
            marginStart = dp(14)
        }

        val name = TextView(this)
        name.text = addon.name
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        name.typeface = android.graphics.Typeface.DEFAULT_BOLD
        name.setTextColor(color(R.color.text_primary))
        name.maxLines = 2
        name.ellipsize = TextUtils.TruncateAt.END
        column.addView(name)

        if (addon.version.isNotEmpty()) {
            val version = TextView(this)
            version.text = getString(R.string.extensions_version, addon.version)
            version.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            version.setTextColor(color(R.color.text_secondary))
            version.setPadding(0, dp(2), 0, 0)
            column.addView(version)
        }

        if (addon.summary.isNotEmpty()) {
            val summary = TextView(this)
            summary.text = addon.summary
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            summary.setTextColor(color(R.color.text_secondary))
            summary.maxLines = 3
            summary.ellipsize = TextUtils.TruncateAt.END
            summary.setPadding(0, dp(4), 0, 0)
            column.addView(summary)
        }
        top.addView(column)
        card.addView(top)
        card.addView(divider())

        val installed = manager.installedExtensions().any { it.id == addon.guid }
        val installingThis = manager.installing && installingStoreGuid == addon.guid
        val label = when {
            installingThis -> R.string.extensions_installing
            installed -> R.string.extensions_store_installed
            else -> R.string.extensions_install
        }
        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.setPadding(dp(8), 0, dp(8), 0)
        val install = actionButton(label, destructive = false) {
            installStoreAddon(addon)
        }
        install.isEnabled = !installed && !manager.installing
        install.alpha = if (install.isEnabled) 1f else 0.5f
        actions.addView(install)
        card.addView(actions)
        return card
    }

    private fun showStoreAddonInfo(addon: StoreAddon) {
        val maxHeight = (resources.displayMetrics.heightPixels * 0.6f)
            .toInt()
            .coerceAtLeast(dp(180))
        val scroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(
                    widthMeasureSpec,
                    View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
                )
            }
        }
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.setPadding(dp(24), dp(8), dp(24), dp(8))
        scroll.addView(column)

        if (addon.version.isNotEmpty()) {
            val version = TextView(this)
            version.text = getString(R.string.extensions_version, addon.version)
            version.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            version.setTextColor(color(R.color.text_secondary))
            version.setPadding(0, 0, 0, dp(12))
            column.addView(version)
        }

        val unknown = getString(R.string.extensions_store_detail_unknown)
        addStoreDetailField(
            column,
            getString(R.string.extensions_store_detail_author),
            addon.author.ifEmpty { unknown },
        )
        addStoreDetailField(
            column,
            getString(R.string.extensions_store_detail_license),
            addon.license.ifEmpty { unknown },
        )
        val formatted = Html.fromHtml(addon.description, Html.FROM_HTML_MODE_LEGACY)
            .toString()
            .trim()
            .ifEmpty { addon.summary }
        // shortcut: detail text capped at 8000 chars, split or paginate if full AMO descriptions are needed
        val description = if (formatted.length > 8000) {
            formatted.take(8000).trimEnd() + "…"
        } else {
            formatted
        }
        if (description.isNotEmpty()) {
            addStoreDetailField(
                column,
                getString(R.string.extensions_store_detail_information),
                description,
            )
        }

        OxideDialog(this)
            .setTitle(addon.name)
            .setView(scroll)
            .setPositiveButton(R.string.extensions_store_detail_close)
            .show()
    }

    private fun addStoreDetailField(
        column: LinearLayout,
        label: String,
        value: String,
    ) {
        val heading = TextView(this)
        heading.text = label.uppercase()
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        heading.typeface = android.graphics.Typeface.DEFAULT_BOLD
        heading.letterSpacing = 0.06f
        heading.setTextColor(color(R.color.text_secondary))
        column.addView(heading)

        val body = TextView(this)
        body.text = value
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        body.setTextColor(color(R.color.text_primary))
        body.setLineSpacing(0f, 1.15f)
        body.setPadding(0, dp(4), 0, dp(14))
        column.addView(body)
    }

    private fun installStoreAddon(addon: StoreAddon) {
        if (manager.installing) {
            return
        }
        installingStoreGuid = addon.guid
        render()
        manager.install(addon.installUrl) { error ->
            if (isFinishing || isDestroyed) {
                return@install
            }
            installingStoreGuid = null
            if (error == null) {
                Toast.makeText(
                    this,
                    R.string.extensions_install_success,
                    Toast.LENGTH_SHORT,
                ).show()
            } else if (!ExtensionErrors.isUserCanceled(error)) {
                Toast.makeText(
                    this,
                    ExtensionErrors.messageRes(error),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            render()
        }
    }

    private fun loadStore(query: String) {
        val request = ++storeRequestId
        val queryValue = query.trim()
        storeQuery = queryValue
        storeLoading = true
        storeError = false
        storeResetScroll = true
        render()
        val language = resources.configuration.locales[0].toLanguageTag()
        storeExecutor.execute {
            val result = runCatching { AddonStore.fetch(queryValue, language) }
            runOnUiThread {
                if (isFinishing || isDestroyed || request != storeRequestId) {
                    return@runOnUiThread
                }
                storeLoading = false
                if (result.isSuccess) {
                    storeAddons.clear()
                    storeAddons.addAll(result.getOrDefault(emptyList()))
                    storeError = false
                } else {
                    storeError = true
                }
                render()
                if (result.isSuccess) {
                    animateStoreResults()
                }
            }
        }
    }

    private fun loadStoreIcon(url: String, view: ImageView) {
        if (url.isEmpty()) {
            return
        }
        val cached = storeIcons.get(url)
        if (cached != null) {
            view.imageTintList = null
            view.setImageBitmap(cached)
            return
        }
        view.tag = url
        iconExecutor.execute {
            val bitmap = fetchStoreIcon(url) ?: return@execute
            iconHandler.post {
                if (isFinishing || isDestroyed || view.tag != url) {
                    return@post
                }
                storeIcons.put(url, bitmap)
                view.imageTintList = null
                view.setImageBitmap(bitmap)
            }
        }
    }

    private fun fetchStoreIcon(url: String): Bitmap? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("Accept", "image/*")
        connection.setRequestProperty("User-Agent", "Oxide/0.1")
        try {
            if (connection.responseCode != 200) {
                return null
            }
            val bytes = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > 512 * 1024) {
                        return null
                    }
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            return null
        } finally {
            connection.disconnect()
        }
    }

    private fun buildExtensionCard(extension: WebExtension): View {
        val meta = extension.metaData
        val card = card()

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(16), dp(12), dp(16), dp(12))

        val icon = ImageView(this)
        icon.setImageResource(R.drawable.ic_extension)
        icon.imageTintList = ColorStateList.valueOf(color(R.color.text_secondary))
        icon.scaleType = ImageView.ScaleType.CENTER_INSIDE
        icon.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        loadIcon(meta.icon, icon)
        top.addView(icon)

        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f,
        ).apply {
            marginStart = dp(14)
        }

        val name = TextView(this)
        name.text = meta.name ?: extension.id
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        name.typeface = android.graphics.Typeface.DEFAULT_BOLD
        name.setTextColor(color(R.color.text_primary))
        name.maxLines = 2
        name.ellipsize = TextUtils.TruncateAt.END
        column.addView(name)

        if (!meta.version.isNullOrEmpty()) {
            val version = TextView(this)
            version.text = getString(R.string.extensions_version, meta.version)
            version.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            version.setTextColor(color(R.color.text_secondary))
            version.setPadding(0, dp(2), 0, 0)
            column.addView(version)
        }

        if (!meta.description.isNullOrEmpty()) {
            val description = TextView(this)
            description.text = meta.description
            description.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            description.setTextColor(color(R.color.text_secondary))
            description.maxLines = 3
            description.ellipsize = TextUtils.TruncateAt.END
            description.setPadding(0, dp(4), 0, 0)
            column.addView(description)
        }
        top.addView(column)

        val enableSwitch = styledSwitch(meta.enabled)
        enableSwitch.setOnCheckedChangeListener { _, checked ->
            manager.setEnabled(extension, checked) { error ->
                if (isFinishing || isDestroyed) {
                    return@setEnabled
                }
                if (error != null) {
                    Toast.makeText(
                        this,
                        R.string.extensions_state_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                    render()
                }
            }
        }
        top.addView(enableSwitch)
        card.addView(top)

        val popupAction = if (meta.enabled) {
            manager.actionFor(extension)?.takeIf { it.enabled == true }
        } else {
            null
        }
        val optionsUrl = meta.optionsPageUrl
        card.addView(divider())

        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.gravity = Gravity.CENTER_VERTICAL
        actions.setPadding(dp(8), 0, dp(8), 0)

        if (popupAction != null) {
            actions.addView(
                actionButton(R.string.extensions_popup, destructive = false) {
                    // An action click needs an active tab, and the extension
                    // page can be open before the browser ever announced one.
                    manager.reassertActiveTab()
                    val action = manager.actionFor(extension)?.takeIf { it.enabled == true }
                        ?: return@actionButton
                    try {
                        action.click()
                    } catch (_: Exception) {
                    }
                },
            )
        }
        if (!optionsUrl.isNullOrEmpty()) {
            actions.addView(
                actionButton(R.string.extensions_settings, destructive = false) {
                    openOptionsPage(optionsUrl)
                },
            )
        }
        actions.addView(
            actionButton(R.string.extensions_remove, destructive = true) {
                confirmRemove(extension)
            },
        )
        card.addView(actions)

        card.addView(divider())

        val privateRow = baseRow(clickable = true)
        privateRow.addView(
            textColumn(
                R.string.extensions_private_tabs,
                getString(R.string.extensions_private_tabs_summary),
                color(R.color.text_secondary),
            ),
        )
        val privateSwitch = styledSwitch(meta.allowedInPrivateBrowsing)
        privateSwitch.setOnCheckedChangeListener { _, checked ->
            manager.setAllowedInPrivateBrowsing(extension, checked) { error ->
                if (isFinishing || isDestroyed) {
                    return@setAllowedInPrivateBrowsing
                }
                if (error != null) {
                    Toast.makeText(
                        this,
                        R.string.extensions_state_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                render()
            }
        }
        privateRow.setOnClickListener { privateSwitch.toggle() }
        privateRow.addView(privateSwitch)
        card.addView(privateRow)

        return card
    }

    private fun buildUblockCard(): View {
        val card = card()
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(16), dp(12), dp(16), dp(12))

        val icon = ImageView(this)
        icon.setImageResource(R.drawable.ic_extension)
        icon.imageTintList = ColorStateList.valueOf(color(R.color.accent))
        icon.scaleType = ImageView.ScaleType.CENTER_INSIDE
        icon.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        row.addView(icon)

        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f,
        ).apply {
            marginStart = dp(14)
        }

        val name = TextView(this)
        name.setText(R.string.extensions_install_ublock)
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        name.typeface = android.graphics.Typeface.DEFAULT_BOLD
        name.setTextColor(color(R.color.text_primary))
        column.addView(name)

        val summary = TextView(this)
        summary.setText(R.string.extensions_install_ublock_summary)
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        summary.setTextColor(color(R.color.text_secondary))
        summary.setPadding(0, dp(2), 0, 0)
        column.addView(summary)
        row.addView(column)

        if (manager.installing) {
            val progress = ProgressBar(this)
            progress.isIndeterminate = true
            progress.layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(8)
            }
            row.addView(progress)
        }

        val install = actionButton(
            if (manager.installing) R.string.extensions_installing else R.string.extensions_install,
            destructive = false,
        ) {
            startUblockInstall()
        }
        install.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        install.isEnabled = !manager.installing
        install.alpha = if (manager.installing) 0.5f else 1f
        row.addView(install)
        card.addView(row)

        val errorRes = installErrorRes
        if (errorRes != null) {
            card.addView(divider())
            val error = TextView(this)
            error.setText(errorRes)
            error.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            error.setTextColor(color(R.color.danger))
            error.setPadding(dp(16), dp(10), dp(16), dp(12))
            card.addView(error)
        }
        return card
    }

    private fun startUblockInstall() {
        if (manager.installing) {
            return
        }
        installErrorRes = null
        render()
        manager.install(ExtensionDefaults.UBLOCK_ORIGIN_URL) { error ->
            if (isFinishing || isDestroyed) {
                return@install
            }
            if (error == null) {
                installErrorRes = null
                Toast.makeText(
                    this,
                    R.string.extensions_install_success,
                    Toast.LENGTH_SHORT,
                ).show()
            } else if (ExtensionErrors.isUserCanceled(error)) {
                installErrorRes = null
            } else {
                installErrorRes = ExtensionErrors.messageRes(error)
            }
            render()
        }
    }

    private fun confirmRemove(extension: WebExtension) {
        val name = extension.metaData.name ?: extension.id
        OxideDialog(this)
            .setTitle(getString(R.string.extensions_remove_confirm_title, name))
            .setMessage(R.string.extensions_remove_confirm_message)
            .setNegativeButton(android.R.string.cancel)
            .setPositiveButton(R.string.extensions_remove, destructive = true) {
                manager.uninstall(extension) { error ->
                    if (isFinishing || isDestroyed) {
                        return@uninstall
                    }
                    if (error != null) {
                        Toast.makeText(
                            this,
                            R.string.extensions_state_failed,
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        Toast.makeText(
                            this,
                            R.string.extensions_removed,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
            .show()
    }

    private fun openOptionsPage(url: String) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, url))
        finishWithTransition()
    }

    // --- Permission prompts -----------------------------------------------

    override fun showExtensionPrompt(
        kind: ExtensionManager.PromptKind,
        extension: WebExtension,
        permissions: Array<String>,
        origins: Array<String>,
        dataCollectionPermissions: Array<String>,
        onResult: (permissionsGranted: Boolean, dataCollectionGranted: Boolean) -> Unit,
    ) {
        if (isFinishing || isDestroyed) {
            onResult(false, false)
            return
        }
        cancelActivePrompt()

        val name = extension.metaData.name ?: extension.id
        val title = when (kind) {
            ExtensionManager.PromptKind.INSTALL ->
                R.string.extension_prompt_install_title
            ExtensionManager.PromptKind.UPDATE ->
                R.string.extension_prompt_update_title
            ExtensionManager.PromptKind.OPTIONAL ->
                R.string.extension_prompt_optional_title
        }
        val positive = when (kind) {
            ExtensionManager.PromptKind.INSTALL -> R.string.extension_prompt_add
            ExtensionManager.PromptKind.UPDATE -> R.string.extension_prompt_update
            ExtensionManager.PromptKind.OPTIONAL -> R.string.permission_allow
        }

        val (view, technicalCheck) = buildPromptView(
            kind,
            name,
            permissions,
            origins,
            dataCollectionPermissions,
        )
        lateinit var session: PromptSession
        val dialog = OxideDialog(this)
            .setTitle(getString(title, name))
            .setView(view)
            .setPositiveButton(positive) {
                session.complete(true, technicalCheck?.isChecked == true)
            }
            .setNegativeButton(android.R.string.cancel) {
                session.complete(false, false)
            }
        session = PromptSession(dialog, onResult)
        activePrompt = session
        dialog.setOnDismissListener { session.complete(false, false) }
        try {
            dialog.show()
        } catch (_: Exception) {
            session.complete(false, false)
        }
    }

    private fun buildPromptView(
        kind: ExtensionManager.PromptKind,
        name: String,
        permissions: Array<String>,
        origins: Array<String>,
        dataCollectionPermissions: Array<String>,
    ): Pair<View, CheckBox?> {
        val maxHeight = (resources.displayMetrics.heightPixels * 0.55f)
            .toInt()
            .coerceAtLeast(dp(160))
        val promptScroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(
                    widthMeasureSpec,
                    View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
                )
            }
        }

        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.setPadding(dp(24), dp(12), dp(24), dp(4))

        val intro = TextView(this)
        intro.text = getString(
            if (kind == ExtensionManager.PromptKind.UPDATE) {
                R.string.extension_prompt_new_permissions
            } else {
                R.string.extension_prompt_permissions
            },
            name,
        )
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        intro.setTextColor(color(R.color.text_primary))
        column.addView(intro)

        val labels = ExtensionPermissions.labels(permissions, origins)
        if (labels.isEmpty()) {
            column.addView(promptLine(getString(R.string.extensions_no_permissions)))
        } else {
            for (label in labels) {
                column.addView(promptLine(permissionText(label)))
            }
        }

        val dataLabels = ExtensionPermissions.dataCollectionLabels(dataCollectionPermissions)
        if (dataLabels.isNotEmpty()) {
            val data = TextView(this)
            data.text = getString(
                R.string.extension_prompt_data_collection,
                dataLabels.joinToString(", ") { permissionText(it) },
            )
            data.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            data.setTextColor(color(R.color.text_secondary))
            data.setPadding(0, dp(10), 0, 0)
            column.addView(data)
        }

        var technicalCheck: CheckBox? = null
        if (kind == ExtensionManager.PromptKind.INSTALL &&
            ExtensionPermissions.requestsTechnicalData(dataCollectionPermissions)
        ) {
            val check = CheckBox(this)
            check.setText(R.string.extension_prompt_technical_data)
            check.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            check.setTextColor(color(R.color.text_primary))
            check.isChecked = false
            check.setPadding(0, dp(10), 0, 0)
            column.addView(check)
            technicalCheck = check
        }

        promptScroll.addView(column)
        return promptScroll to technicalCheck
    }

    private fun permissionText(label: ExtensionPermissions.Label): String =
        when (label) {
            is ExtensionPermissions.Label.Text -> getString(label.resId)
            is ExtensionPermissions.Label.Raw -> label.text
        }

    private fun promptLine(text: String): TextView {
        val line = TextView(this)
        line.text = "• $text"
        line.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        line.setTextColor(color(R.color.text_primary))
        line.setPadding(0, dp(6), 0, 0)
        return line
    }

    private fun cancelActivePrompt() {
        val session = activePrompt ?: return
        session.complete(false, false)
        try {
            session.dialog.dismiss()
        } catch (_: Exception) {
        }
    }

    private inner class PromptSession(
        val dialog: OxideDialog,
        private val onResult: (Boolean, Boolean) -> Unit,
    ) {
        private var completed = false

        fun complete(granted: Boolean, dataGranted: Boolean) {
            if (completed) {
                return
            }
            completed = true
            if (activePrompt === this) {
                activePrompt = null
            }
            onResult(granted, dataGranted)
        }
    }

    // --- Extension popup --------------------------------------------------

    override fun showExtensionPopup(extension: WebExtension, session: GeckoSession): Boolean {
        if (isFinishing || isDestroyed) {
            return false
        }
        dismissPopup()

        val dialog = Dialog(this)
        try {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setContentView(R.layout.dialog_extension_popup)
            dialog.setCanceledOnTouchOutside(true)
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

            val title = dialog.findViewById<TextView>(R.id.extension_popup_title)
            title.text = extension.metaData.name ?: extension.id
            val geckoView = dialog.findViewById<GeckoView>(R.id.extension_popup_view)
            geckoView.setSession(session)
            dialog.findViewById<View>(R.id.extension_popup_close).setOnClickListener {
                dialog.dismiss()
            }

            popupDialog = dialog
            popupSession = session
            popupView = geckoView
            dialog.setOnDismissListener {
                if (popupDialog === dialog) {
                    popupDialog = null
                    releasePopupView()
                }
            }

            dialog.show()
            val width = min((resources.displayMetrics.widthPixels * 0.92f).toInt(), dp(400))
            val height = min((resources.displayMetrics.heightPixels * 0.72f).toInt(), dp(620))
            dialog.window?.setLayout(width, height)
            return true
        } catch (_: Exception) {
            if (popupDialog === dialog) {
                popupDialog = null
                releasePopupView()
            } else {
                try {
                    session.close()
                } catch (_: Exception) {
                }
            }
            return false
        }
    }

    private fun dismissPopup() {
        val dialog = popupDialog ?: return
        popupDialog = null
        try {
            dialog.dismiss()
        } catch (_: Exception) {
        }
        releasePopupView()
    }

    private fun releasePopupView() {
        val view = popupView
        val session = popupSession
        popupView = null
        popupSession = null
        try {
            view?.releaseSession()
        } catch (_: Exception) {
        }
        try {
            session?.close()
        } catch (_: Exception) {
        }
    }

    private fun loadIcon(image: Image?, view: ImageView) {
        if (image == null) {
            return
        }
        try {
            image.getBitmap(dp(44)).accept(
                { bitmap ->
                    if (bitmap != null && !isFinishing && !isDestroyed) {
                        view.imageTintList = null
                        view.setImageBitmap(bitmap)
                    }
                },
                { },
            )
        } catch (_: Exception) {
        }
    }

    // --- Layout helpers ---------------------------------------------------

    private fun card(): LinearLayout {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.background = ContextCompat.getDrawable(this, R.drawable.bg_settings_card)
        card.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            setMargins(dp(16), 0, dp(16), dp(8))
        }
        return card
    }

    private fun sectionHeader(titleRes: Int): TextView {
        val header = TextView(this)
        header.text = getString(titleRes).uppercase()
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        header.typeface = android.graphics.Typeface.DEFAULT_BOLD
        header.letterSpacing = 0.08f
        header.setTextColor(color(R.color.text_secondary))
        val first = content.childCount == 0
        header.setPadding(dp(32), if (first) dp(14) else dp(24), dp(16), dp(8))
        return header
    }

    private fun emptyState(): TextView {
        val empty = TextView(this)
        empty.setText(R.string.extensions_empty)
        empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        empty.setTextColor(color(R.color.text_secondary))
        empty.gravity = Gravity.CENTER
        empty.setPadding(dp(16), dp(20), dp(16), dp(20))
        return empty
    }

    private fun divider(): View {
        val divider = View(this)
        divider.setBackgroundColor(color(R.color.settings_divider))
        divider.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(1),
        ).apply {
            marginStart = dp(16)
        }
        return divider
    }

    private fun baseRow(clickable: Boolean): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(56)
        row.setPadding(dp(16), dp(10), dp(16), dp(10))
        row.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        if (clickable) {
            row.isClickable = true
            row.isFocusable = true
            val value = TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
            if (value.resourceId != 0) {
                row.setBackgroundResource(value.resourceId)
            }
        }
        return row
    }

    private fun textColumn(
        titleRes: Int,
        subtitle: CharSequence?,
        subtitleColor: Int,
    ): LinearLayout {
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f,
        )

        val title = TextView(this)
        title.setText(titleRes)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        title.setTextColor(color(R.color.text_primary))
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        column.addView(title)

        if (!subtitle.isNullOrEmpty()) {
            val summary = TextView(this)
            summary.text = subtitle
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            summary.setTextColor(subtitleColor)
            summary.maxLines = 2
            summary.setPadding(0, dp(2), 0, 0)
            column.addView(summary)
        }
        return column
    }

    private fun styledSwitch(checked: Boolean): Switch {
        val toggle = Switch(this)
        toggle.showText = false
        toggle.isChecked = checked
        toggle.trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(color(R.color.accent), color(R.color.switch_track_off)),
        )
        toggle.thumbTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(color(R.color.switch_thumb_on), color(R.color.switch_thumb_off)),
        )
        toggle.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            marginStart = dp(12)
        }
        return toggle
    }

    private fun actionButton(
        titleRes: Int,
        destructive: Boolean,
        onClick: () -> Unit,
    ): TextView {
        val button = TextView(this)
        button.setText(titleRes)
        button.gravity = Gravity.CENTER
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        button.typeface = android.graphics.Typeface.DEFAULT_BOLD
        button.setTextColor(color(if (destructive) R.color.danger else R.color.accent))
        button.setPadding(dp(8), dp(12), dp(8), dp(12))
        button.isClickable = true
        button.isFocusable = true
        button.layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f,
        )
        val value = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, value, true)
        if (value.resourceId != 0) {
            button.setBackgroundResource(value.resourceId)
        }
        button.setOnClickListener { onClick() }
        return button
    }

    // --- Page transitions -------------------------------------------------

    private fun applyOpenTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_OPEN,
                if (animationsEnabled()) R.anim.settings_page_slide_in else 0,
                0,
            )
        }
    }

    private fun finishWithTransition() {
        val animate = animationsEnabled()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_CLOSE,
                0,
                if (animate) R.anim.settings_page_slide_out else 0,
            )
            finish()
        } else {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, if (animate) R.anim.settings_page_slide_out else 0)
        }
    }

    private fun animationsEnabled(): Boolean {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            return false
        }
        return try {
            android.provider.Settings.Global.getFloat(
                contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f &&
                android.provider.Settings.Global.getFloat(
                    contentResolver,
                    android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE,
                    1f,
                ) > 0f &&
                android.provider.Settings.Global.getFloat(
                    contentResolver,
                    android.provider.Settings.Global.WINDOW_ANIMATION_SCALE,
                    1f,
                ) > 0f
        } catch (_: SecurityException) {
            true
        }
    }

    private fun applyEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = bars.bottom,
            )
            insets
        }
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_URL = "url"
    }
}
