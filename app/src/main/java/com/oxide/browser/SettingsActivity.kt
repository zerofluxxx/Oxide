package com.oxide.browser

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/**
 * Full-screen settings in the style of Firefox for Android: category headers,
 * rows that show their active value, switches, and sub-pages for choices.
 */
class SettingsActivity : OxideActivity() {

    private lateinit var settings: SettingsStore
    private lateinit var titleView: TextView
    private lateinit var contentView: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var pageView: FrameLayout
    private lateinit var root: View

    private val screens = ArrayDeque<Screen>()
    private val toggleRefreshers = ArrayList<() -> Unit>()
    private val permissionRefreshers = ArrayList<() -> Unit>()

    private val sitePermissions: SitePermissionStore
        get() = (application as OxideApplication).sitePermissions

    private val fastOutSlowIn: Interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private var pageAnimator: Animator? = null
    private var pageSnapshot: ImageView? = null
    private var pageSnapshotBitmap: Bitmap? = null

    private val defaultBrowserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        refreshToggles()
    }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            navigateBack()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Oxide_Settings)
        super.onCreate(savedInstanceState)
        settings = SettingsStore(this)
        setContentView(R.layout.activity_settings)

        root = findViewById(R.id.settings_root)
        titleView = findViewById(R.id.glass_header_title)
        contentView = findViewById(R.id.settings_content)
        scrollView = findViewById(R.id.settings_scroll)
        pageView = findViewById(R.id.settings_page)
        GlassUi.setupWindow(this, root)
        GlassUi.bindHeader(findViewById(R.id.settings_header), "", ::navigateBack)

        applyOpenTransition()
        onBackPressedDispatcher.addCallback(this, backCallback)

        screens.addLast(buildRootScreen())
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::settings.isInitialized) {
            refreshToggles()
            refreshPermissionRows()
        }
    }

    private fun navigateBack() {
        if (screens.size > 1) {
            screens.removeLast()
            render(forward = false, animate = true)
        } else {
            finishWithTransition()
        }
    }

    private fun push(screen: Screen) {
        screens.addLast(screen)
        render(forward = true, animate = true)
    }

    private fun render(forward: Boolean = true, animate: Boolean = false) {
        endPageAnimation()
        val shouldAnimate = animate && animationsEnabled() && pageView.isLaidOut &&
            pageView.width > 0 && pageView.height > 0
        val snapshot = if (shouldAnimate) capturePage() else null

        val screen = screens.last()
        titleView.setText(screen.titleRes)
        contentView.removeAllViews()
        toggleRefreshers.clear()
        permissionRefreshers.clear()
        scrollView.scrollTo(0, 0)

        for (row in screen.rows()) {
            if (row is Row.Section) {
                contentView.addView(GlassUi.sectionHeader(this, getString(row.titleRes)))
                continue
            }
            val card = GlassUi.card(this)
            card.addView(buildRow(row))
            contentView.addView(card)
        }

        if (snapshot != null) {
            startPageAnimation(snapshot, forward)
        }
    }

    private fun capturePage(): Bitmap? {
        val width = pageView.width
        val height = pageView.height
        if (width <= 0 || height <= 0) {
            return null
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            pageView.draw(Canvas(bitmap))
        }
    }

    private fun startPageAnimation(bitmap: Bitmap, forward: Boolean) {
        val width = pageView.width.toFloat()
        if (width <= 0f) {
            bitmap.recycle()
            return
        }
        val snapshot = ImageView(this).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        pageView.addView(snapshot)
        pageSnapshot = snapshot
        pageSnapshotBitmap = bitmap

        val incomingFrom = if (forward) width else -width * PAGE_PARALLAX_FRACTION
        val outgoingTo = if (forward) -width * PAGE_PARALLAX_FRACTION else width
        scrollView.translationX = incomingFrom
        scrollView.alpha = 0f
        titleView.alpha = 0f
        snapshot.translationX = 0f
        snapshot.alpha = 1f

        val animator = ValueAnimator.ofFloat(0f, 1f)
        animator.duration = PAGE_TRANSITION_MS
        animator.interpolator = fastOutSlowIn
        animator.addUpdateListener { animation ->
            val t = animation.animatedFraction
            scrollView.translationX = incomingFrom * (1f - t)
            scrollView.alpha = t
            titleView.alpha = t
            snapshot.translationX = outgoingTo * t
            snapshot.alpha = 1f - t
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (pageAnimator !== animation) {
                    return
                }
                pageAnimator = null
                releasePageAnimation()
            }
        })
        pageAnimator = animator
        animator.start()
    }

    private fun endPageAnimation() {
        val animator = pageAnimator
        pageAnimator = null
        animator?.cancel()
        releasePageAnimation()
    }

    private fun releasePageAnimation() {
        if (!::scrollView.isInitialized) {
            return
        }
        scrollView.alpha = 1f
        scrollView.translationX = 0f
        if (::titleView.isInitialized) {
            titleView.alpha = 1f
        }
        pageSnapshot?.let { pageView.removeView(it) }
        pageSnapshot = null
        pageSnapshotBitmap?.recycle()
        pageSnapshotBitmap = null
    }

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

    override fun onDestroy() {
        endPageAnimation()
        super.onDestroy()
    }

    private companion object {
        private const val PAGE_TRANSITION_MS = 220L
        private const val PAGE_PARALLAX_FRACTION = 0.25f
    }

    private fun buildRow(row: Row): View {
        return when (row) {
            is Row.Section -> error("sections are handled by render()")
            is Row.Toggle -> buildToggleRow(row)
            is Row.Value -> buildValueRow(row)
            is Row.Choice -> buildChoiceRow(row)
            is Row.Action -> buildActionRow(row)
            is Row.Info -> buildInfoRow(row)
            is Row.Permission -> buildPermissionRow(row)
            is Row.Slider -> buildSliderRow(row)
        }
    }

    private fun baseRow(clickable: Boolean): LinearLayout =
        GlassUi.row(this, clickable).apply {
            setPadding(dp(16), dp(10), dp(12), dp(10))
        }

    private fun textColumn(titleRes: Int, subtitle: CharSequence?, subtitleColor: Int): LinearLayout =
        GlassUi.textColumn(this, getString(titleRes), subtitle, subtitleColor)

    private fun textColumn(titleText: CharSequence, subtitle: CharSequence?, subtitleColor: Int): LinearLayout =
        GlassUi.textColumn(this, titleText, subtitle, subtitleColor)

    private fun buildToggleRow(row: Row.Toggle): View {
        val view = baseRow(clickable = true)
        view.addView(textColumn(row.titleRes, row.summaryRes?.let(::getString), color(R.color.glass_text_secondary)))

        val toggle = GlassUi.toggle(this, row.checked())

        var updating = false
        val setChecked = { checked: Boolean ->
            updating = true
            toggle.isChecked = checked
            updating = false
        }
        setChecked(row.checked())
        toggle.setOnCheckedChangeListener { _, checked ->
            if (!updating) {
                row.onChange(checked)
            }
        }
        view.setOnClickListener { toggle.toggle() }
        view.addView(toggle)
        toggleRefreshers.add { setChecked(row.checked()) }
        return view
    }

    private fun buildValueRow(row: Row.Value): View {
        val view = baseRow(clickable = true)
        val subtitle = row.value().toString()
        view.addView(textColumn(row.titleRes, subtitle.ifEmpty { null }, color(R.color.glass_teal)))
        view.addView(GlassUi.chevron(this))
        view.setOnClickListener { row.onClick() }
        return view
    }

    private fun buildChoiceRow(row: Row.Choice): View {
        val view = baseRow(clickable = true)
        val iconRes = row.iconRes
        val iconUrl = row.iconUrl
        if (iconRes != null || iconUrl != null) {
            val icon = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                    marginEnd = dp(14)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                imageTintList = ColorStateList.valueOf(color(R.color.glass_teal))
            }
            if (iconRes != null) {
                icon.setImageResource(iconRes)
            } else if (iconUrl != null) {
                FaviconLoader.load(icon, iconUrl, false, R.drawable.ic_globe, monochrome = true)
            }
            view.addView(icon)
        }
        val title = row.titleText ?: getString(row.titleRes ?: error("choice row needs a title"))
        view.addView(
            textColumn(
                title,
                row.summaryText ?: row.summaryRes?.let(::getString),
                color(R.color.glass_text_secondary),
            ),
        )
        val remove = row.onRemove?.let { onRemove ->
            ImageView(this).apply {
                setImageResource(R.drawable.ic_delete)
                imageTintList = ColorStateList.valueOf(color(R.color.glass_text_secondary))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(10), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                    marginStart = dp(4)
                }
                contentDescription = getString(
                    R.string.search_engine_remove_description,
                    row.titleText ?: row.titleRes?.let(::getString),
                )
                isClickable = true
                isFocusable = true
                setOnClickListener { onRemove() }
            }
        }
        if (remove != null) {
            view.addView(remove)
        }
        val check = ImageView(this)
        check.setImageResource(R.drawable.ic_check)
        check.imageTintList = ColorStateList.valueOf(color(R.color.glass_teal))
        val size = dp(20)
        check.layoutParams = LinearLayout.LayoutParams(size, size).apply {
            marginStart = dp(12)
        }
        check.visibility = if (row.selected) View.VISIBLE else View.INVISIBLE
        view.addView(check)
        view.isSelected = row.selected
        view.setOnClickListener { row.onClick() }
        return view
    }

    private fun buildActionRow(row: Row.Action): View {
        val label = GlassUi.actionButton(this, getString(row.titleRes), row.destructive) { row.onClick() }
        val view = baseRow(clickable = false)
        view.gravity = Gravity.CENTER
        view.addView(label)
        return view
    }

    private fun buildInfoRow(row: Row.Info): View {
        val view = baseRow(clickable = false)
        view.addView(textColumn(row.titleRes, row.value, color(R.color.glass_text_secondary)))
        return view
    }

    private fun buildPermissionRow(row: Row.Permission): View {
        val view = baseRow(clickable = true)
        val icon = ImageView(this).apply {
            setImageResource(row.iconRes)
            imageTintList = ColorStateList.valueOf(color(R.color.glass_teal))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                marginEnd = dp(14)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        view.addView(icon)
        view.addView(textColumn(row.titleRes, null, color(R.color.glass_text_secondary)))
        val status = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 2
            gravity = Gravity.END
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(8) }
        }
        view.addView(status)
        view.addView(GlassUi.chevron(this))
        val refresh = {
            status.text = row.status()
            status.setTextColor(
                color(if (row.statusIsError()) R.color.danger else R.color.glass_teal),
            )
        }
        refresh()
        view.setOnClickListener { row.onClick() }
        permissionRefreshers.add { refresh() }
        return view
    }

    private fun buildSliderRow(row: Row.Slider): View {
        val container = LinearLayout(this)
        container.orientation = LinearLayout.VERTICAL
        container.setPadding(dp(16), dp(12), dp(12), dp(16))
        container.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val title = TextView(this)
        title.setText(row.titleRes)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        title.setTextColor(color(R.color.glass_text_primary))
        title.maxLines = 1
        title.ellipsize = android.text.TextUtils.TruncateAt.END
        title.layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f,
        )
        val value = TextView(this)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        value.typeface = Typeface.DEFAULT_BOLD
        value.setTextColor(color(R.color.glass_teal))
        value.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(12) }
        header.addView(title)
        header.addView(value)
        container.addView(header)

        row.summaryRes?.let { summaryRes ->
            val summary = TextView(this)
            summary.setText(summaryRes)
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            summary.setTextColor(color(R.color.glass_text_secondary))
            summary.maxLines = 3
            summary.setPadding(0, dp(2), 0, 0)
            container.addView(summary)
        }

        val seek = SeekBar(this)
        seek.max = (200 - 50) / 5
        seek.splitTrack = false
        seek.progressTintList = ColorStateList.valueOf(color(R.color.glass_teal))
        seek.thumbTintList = ColorStateList.valueOf(color(R.color.glass_teal))
        seek.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }

        val preview = TextView(this)
        preview.setText(R.string.settings_accessibility_preview)
        preview.setTextColor(color(R.color.glass_text_primary))
        preview.background = ContextCompat.getDrawable(this, R.drawable.bg_glass_card)
        preview.setPadding(dp(12), dp(10), dp(12), dp(10))
        preview.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }

        val apply = { percent: Int ->
            value.text = "$percent%"
            preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * percent / 100f)
        }
        apply(row.value())
        seek.progress = ((row.value() - 50) / 5).coerceIn(0, seek.max)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val percent = 50 + progress * 5
                apply(percent)
                row.onChange(percent)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) = Unit

            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        })
        container.addView(seek)
        container.addView(preview)
        return container
    }

    private fun refreshToggles() {
        for (refresh in toggleRefreshers.toList()) {
            refresh()
        }
    }

    private fun refreshPermissionRows() {
        for (refresh in permissionRefreshers.toList()) {
            refresh()
        }
    }

    // --- Screens ----------------------------------------------------------

    private fun buildRootScreen(): Screen = Screen(R.string.settings_title) {
        buildList {
            add(Row.Section(R.string.settings_section_general))
            add(
                Row.Value(
                    titleRes = R.string.settings_search_title,
                    value = { settings.searchEngine.label(this@SettingsActivity) },
                    onClick = { push(buildSearchEngineScreen()) },
                ),
            )
            add(
                Row.Value(
                    titleRes = R.string.settings_tab_title,
                    value = { getString(settings.tabClosePolicy.labelRes) },
                    onClick = { push(buildTabCloseScreen()) },
                ),
            )
            add(
                Row.Value(
                    titleRes = R.string.settings_startup_title,
                    value = { getString(settings.startPageMode.labelRes) },
                    onClick = { push(buildStartPageScreen()) },
                ),
            )
            add(
                Row.Value(
                    titleRes = R.string.settings_language_title,
                    value = { getString(settings.language.labelRes) },
                    onClick = { push(buildLanguageScreen()) },
                ),
            )
            add(
                Row.Value(
                    titleRes = R.string.settings_accessibility_title,
                    value = { "" },
                    onClick = { push(buildAccessibilityScreen()) },
                ),
            )
            if (DefaultBrowser.isSupported(this@SettingsActivity)) {
                add(
                    Row.Toggle(
                        titleRes = R.string.settings_default_browser_title,
                        summaryRes = R.string.settings_default_browser_summary,
                        checked = { DefaultBrowser.isDefault(this@SettingsActivity) },
                        onChange = { enable -> requestDefaultBrowser(enable) },
                    ),
                )
            }

            add(Row.Section(R.string.settings_section_privacy))
            add(
                Row.Value(
                    titleRes = R.string.settings_https_only_title,
                    value = { getString(settings.httpsOnlyMode.labelRes) },
                    onClick = { push(buildHttpsOnlyScreen()) },
                ),
            )
            add(
                Row.Value(
                    titleRes = R.string.settings_webrtc_policy_title,
                    value = { getString(settings.webrtcIpHandlingPolicy.labelRes) },
                    onClick = { push(buildWebRtcPolicyScreen()) },
                ),
            )
            add(
                Row.Value(
                    titleRes = R.string.settings_doh_title,
                    value = { getString(settings.dohProtection.labelRes) },
                    onClick = { push(buildDohScreen()) },
                ),
            )
            add(
                Row.Value(
                    titleRes = R.string.settings_tracking_title,
                    value = { getString(settings.trackingProtection.labelRes) },
                    onClick = { push(buildTrackingScreen()) },
                ),
            )
            add(
                Row.Value(
                    titleRes = R.string.settings_site_permissions_title,
                    value = { sitePermissionsValue() },
                    onClick = { push(buildSitePermissionsScreen()) },
                ),
            )
            add(
                Row.Value(
                    titleRes = R.string.settings_clear_data_title,
                    value = { getString(R.string.settings_clear_data_summary) },
                    onClick = { push(buildClearDataScreen()) },
                ),
            )
            add(
                Row.Value(
                    titleRes = R.string.settings_clear_on_exit_title,
                    value = {
                        getString(
                            if (settings.clearOnExit) {
                                R.string.settings_clear_on_exit_on
                            } else {
                                R.string.settings_clear_on_exit_off
                            },
                        )
                    },
                    onClick = { push(buildClearOnExitScreen()) },
                ),
            )

            add(Row.Section(R.string.settings_section_advanced))
            add(
                Row.Value(
                    titleRes = R.string.settings_open_in_app_title,
                    value = { getString(settings.externalLinkPolicy.labelRes) },
                    onClick = { push(buildExternalLinksScreen()) },
                ),
            )
            add(
                Row.Toggle(
                    titleRes = R.string.settings_remote_debugging_title,
                    summaryRes = R.string.settings_remote_debugging_summary,
                    checked = { settings.remoteDebugging },
                    onChange = { enabled ->
                        settings.remoteDebugging = enabled
                        applyRuntimeSettings()
                    },
                ),
            )

            add(Row.Section(R.string.settings_section_about))
            add(
                Row.Info(
                    titleRes = R.string.settings_about_version,
                    value = VersionInfo.display(oxideVersion()),
                ),
            )
            add(
                Row.Info(
                    titleRes = R.string.settings_about_geckoview,
                    value = VersionInfo.display(org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION),
                ),
            )
        }
    }

    private fun buildAccessibilityScreen(): Screen =
        Screen(R.string.settings_accessibility_title) {
            buildList {
                add(
                    Row.Toggle(
                        titleRes = R.string.settings_accessibility_auto_font_title,
                        summaryRes = R.string.settings_accessibility_auto_font_summary,
                        checked = { settings.automaticFontSizing },
                        onChange = { enabled ->
                            settings.automaticFontSizing = enabled
                            applyRuntimeSettings()
                            render()
                        },
                    ),
                )
                if (!settings.automaticFontSizing) {
                    add(
                        Row.Slider(
                            titleRes = R.string.settings_accessibility_font_size_title,
                            summaryRes = R.string.settings_accessibility_font_size_summary,
                            value = { settings.fontSizePercent },
                            onChange = { percent ->
                                settings.fontSizePercent = percent
                                applyRuntimeSettings()
                            },
                        ),
                    )
                }
                add(
                    Row.Toggle(
                        titleRes = R.string.settings_accessibility_zoom_title,
                        summaryRes = R.string.settings_accessibility_zoom_summary,
                        checked = { settings.zoomOnAllWebsites },
                        onChange = { enabled ->
                            settings.zoomOnAllWebsites = enabled
                            applyRuntimeSettings()
                        },
                    ),
                )
            }
        }

    private fun buildExternalLinksScreen(): Screen = Screen(R.string.settings_open_in_app_title) {
        ExternalLinkPolicy.entries.map { policy ->
            Row.Choice(
                titleRes = policy.labelRes,
                selected = settings.externalLinkPolicy == policy,
                onClick = {
                    settings.externalLinkPolicy = policy
                    popAndRefresh()
                },
            )
        }
    }

    private fun oxideVersion(): String? = try {
        packageManager.getPackageInfo(packageName, 0).versionName
    } catch (_: Exception) {
        null
    }

    private fun sitePermissionsValue(): CharSequence {
        val policies = SitePermissionKind.entries
            .filter { it != SitePermissionKind.AUTOPLAY }
            .map { settings.sitePermission(it) }
            .toSet()
        return if (policies.size == 1) {
            getString(policies.first().labelRes)
        } else {
            getString(R.string.settings_site_permissions_mixed)
        }
    }

    private fun buildHttpsOnlyScreen(): Screen = Screen(R.string.settings_https_only_title) {
        HttpsOnlyMode.entries.map { mode ->
            Row.Choice(
                titleRes = mode.labelRes,
                selected = settings.httpsOnlyMode == mode,
                onClick = {
                    settings.httpsOnlyMode = mode
                    applyRuntimeSettings()
                    popAndRefresh()
                },
            )
        }
    }

    private fun buildWebRtcPolicyScreen(): Screen =
        Screen(R.string.settings_webrtc_policy_title) {
            WebRtcIpHandlingPolicy.entries.map { policy ->
                Row.Choice(
                    titleRes = policy.labelRes,
                    selected = settings.webrtcIpHandlingPolicy == policy,
                    onClick = {
                        settings.webrtcIpHandlingPolicy = policy
                        applyRuntimeSettings()
                        popAndRefresh()
                    },
                )
            }
        }

    private fun buildDohScreen(): Screen = Screen(R.string.settings_doh_title) {
        buildList {
            for (level in DohProtection.entries) {
                add(
                    Row.Choice(
                        titleRes = level.labelRes,
                        selected = settings.dohProtection == level,
                        summaryRes = level.summaryRes,
                        onClick = {
                            if (settings.dohProtection != level) {
                                settings.dohProtection = level
                                applyRuntimeSettings()
                            }
                            render()
                        },
                    ),
                )
            }
            add(
                Row.Value(
                    titleRes = R.string.settings_doh_provider_title,
                    value = { getString(settings.dohProvider.labelRes) },
                    onClick = { push(buildDohProviderScreen()) },
                ),
            )
        }
    }

    private fun buildDohProviderScreen(): Screen = Screen(R.string.settings_doh_provider_title) {
        buildList {
            for (provider in DohProvider.entries) {
                add(
                    Row.Choice(
                        titleRes = provider.labelRes,
                        selected = settings.dohProvider == provider,
                        onClick = {
                            if (provider == DohProvider.CUSTOM &&
                                DohProvider.normalizeCustomUri(settings.dohCustomUri) == null
                            ) {
                                showCustomDohDialog()
                            } else {
                                settings.dohProvider = provider
                                applyRuntimeSettings()
                                popAndRefresh()
                            }
                        },
                    ),
                )
            }
            if (settings.dohProvider == DohProvider.CUSTOM) {
                add(
                    Row.Value(
                        titleRes = R.string.settings_doh_custom_title,
                        value = { settings.dohCustomUri },
                        onClick = { showCustomDohDialog() },
                    ),
                )
            }
        }
    }

    private fun buildTrackingScreen(): Screen = Screen(R.string.settings_tracking_title) {
        TrackingProtection.entries.map { level ->
            Row.Choice(
                titleRes = level.labelRes,
                selected = settings.trackingProtection == level,
                onClick = {
                    settings.trackingProtection = level
                    applyRuntimeSettings()
                    popAndRefresh()
                },
            )
        }
    }

    private fun buildSitePermissionsScreen(): Screen =
        Screen(R.string.settings_site_permissions_title) {
            buildList {
                add(Row.Section(R.string.settings_permissions_title))
                for (kind in SitePermissionKind.entries) {
                    add(
                        Row.Permission(
                            iconRes = kind.iconRes,
                            titleRes = kind.labelRes,
                            status = { permissionStatus(kind) },
                            statusIsError = { isAndroidBlocked(kind) },
                            onClick = {
                                if (isAndroidBlocked(kind)) {
                                    openAppInfo()
                                } else {
                                    push(buildSitePermissionPolicyScreen(kind))
                                }
                            },
                        ),
                    )
                }
                add(
                    Row.Permission(
                        iconRes = R.drawable.ic_globe,
                        titleRes = R.string.settings_permissions_exceptions,
                        status = {
                            getString(
                                R.string.settings_permissions_exceptions_count,
                                sitePermissions.entries().map { it.origin }.distinct().size,
                            )
                        },
                        statusIsError = { false },
                        onClick = { push(buildExceptionsScreen()) },
                    ),
                )
                add(
                    Row.Toggle(
                        titleRes = R.string.settings_auto_revoke_permissions,
                        summaryRes = R.string.settings_auto_revoke_permissions_summary,
                        checked = { settings.autoRevokePermissions },
                        onChange = { enabled -> settings.autoRevokePermissions = enabled },
                    ),
                )
            }
        }

    private fun permissionStatus(kind: SitePermissionKind): CharSequence {
        if (isAndroidBlocked(kind)) {
            return getString(R.string.settings_permissions_blocked_by_android)
        }
        return if (kind == SitePermissionKind.AUTOPLAY) {
            getString(settings.autoplayPolicy.labelRes)
        } else {
            getString(settings.sitePermission(kind).labelRes)
        }
    }

    private fun isAndroidBlocked(kind: SitePermissionKind): Boolean =
        kind.usesAndroidPermission && !SitePermissionAndroid.isGranted(this, kind)

    private fun openAppInfo() {
        runCatching {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName"),
                ),
            )
        }
    }

    private fun buildSitePermissionPolicyScreen(kind: SitePermissionKind): Screen =
        Screen(kind.labelRes) {
            if (kind == SitePermissionKind.AUTOPLAY) {
                AutoplayPolicy.entries.map { policy ->
                    Row.Choice(
                        titleRes = policy.labelRes,
                        selected = settings.autoplayPolicy == policy,
                        onClick = {
                            settings.autoplayPolicy = policy
                            applyRuntimeSettings()
                            popAndRefresh()
                        },
                    )
                }
            } else {
                SitePermissionPolicy.entries.map { policy ->
                    Row.Choice(
                        titleRes = policy.labelRes,
                        selected = settings.sitePermission(kind) == policy,
                        onClick = {
                            settings.setSitePermission(kind, policy)
                            popAndRefresh()
                        },
                    )
                }
            }
        }

    private fun buildExceptionsScreen(): Screen =
        Screen(R.string.settings_permissions_exceptions) {
            val exceptions = sitePermissions.entries().groupBy { it.origin }
            if (exceptions.isEmpty()) {
                listOf(
                    Row.Info(
                        titleRes = R.string.settings_permissions_exceptions_empty,
                        value = "",
                    ),
                )
            } else {
                exceptions.map { (origin, entries) ->
                    Row.Choice(
                        titleText = origin,
                        summaryText = entries.joinToString(", ") {
                            getString(it.kind.labelRes)
                        },
                        selected = false,
                        onClick = {},
                        onRemove = { removeExceptions(origin) },
                    )
                }
            }
        }

    private fun removeExceptions(origin: String) {
        val kinds = sitePermissions.entries()
            .filter { it.origin == origin }
            .map { it.kind }
        sitePermissions.removeOrigin(origin)
        val runtime = (application as OxideApplication).runtime
        kinds.forEach { SitePermissionGecko.revoke(runtime, origin, it) }
        render()
    }

    private fun buildClearDataScreen(): Screen = Screen(R.string.settings_clear_data_title) {
        buildList {
            for (type in ClearDataType.DEFAULT) {
                add(
                    Row.Toggle(
                        titleRes = type.labelRes,
                        summaryRes = null,
                        checked = { type in settings.clearDataTypes },
                        onChange = { enabled ->
                            val current = settings.clearDataTypes.toMutableSet()
                            if (enabled) {
                                current.add(type)
                            } else {
                                current.remove(type)
                            }
                            settings.clearDataTypes = current
                        },
                    ),
                )
            }
            add(
                Row.Action(
                    titleRes = R.string.settings_clear_data_button,
                    destructive = true,
                    onClick = { confirmClearData() },
                ),
            )
        }
    }

    private fun buildClearOnExitScreen(): Screen =
        Screen(R.string.settings_clear_on_exit_title) {
            buildList {
                add(
                    Row.Toggle(
                        titleRes = R.string.settings_clear_on_exit_title,
                        summaryRes = R.string.settings_clear_on_exit_summary,
                        checked = { settings.clearOnExit },
                        onChange = { enabled ->
                            settings.clearOnExit = enabled
                            settings.pendingClearOnExit = enabled
                        },
                    ),
                )
                for (type in ClearDataType.entries) {
                    add(
                        Row.Toggle(
                            titleRes = type.labelRes,
                            summaryRes = type.summaryRes,
                            checked = { type in settings.clearOnExitTypes },
                            onChange = { enabled ->
                                val current = settings.clearOnExitTypes.toMutableSet()
                                if (enabled) {
                                    current.add(type)
                                } else {
                                    current.remove(type)
                                }
                                settings.clearOnExitTypes = current
                            },
                        ),
                    )
                }
            }
        }

    private fun showCustomDohDialog() {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.settings_doh_custom_hint)
            setText(settings.dohCustomUri)
            setSingleLine(true)
            setTextColor(color(R.color.glass_text_primary))
            setHintTextColor(color(R.color.glass_text_secondary))
        }
        val container = FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        val dialog = OxideDialog(this)
            .setTitle(R.string.settings_doh_custom_title)
            .setView(container)
            .setNegativeButton(android.R.string.cancel)
        dialog.setPositiveButton(android.R.string.ok, dismissOnClick = false) {
            val normalized = DohProvider.normalizeCustomUri(input.text.toString())
            if (normalized == null) {
                Toast.makeText(
                    this,
                    R.string.settings_doh_custom_invalid,
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                settings.dohCustomUri = normalized
                settings.dohProvider = DohProvider.CUSTOM
                applyRuntimeSettings()
                dialog.dismiss()
                popAndRefresh()
            }
        }
        dialog.show()
    }

    private fun confirmClearData() {
        if (settings.clearDataTypes.isEmpty()) {
            Toast.makeText(this, R.string.settings_clear_data_none, Toast.LENGTH_SHORT).show()
            return
        }
        OxideDialog(this)
            .setTitle(R.string.settings_clear_data_confirm_title)
            .setMessage(R.string.settings_clear_data_confirm_message)
            .setNegativeButton(android.R.string.cancel)
            .setPositiveButton(R.string.clear_data_confirm, destructive = true) {
                BrowsingDataCleaner.clear(this, settings.clearDataTypes) { success ->
                    Toast.makeText(
                        this,
                        if (success) R.string.clear_data_done else R.string.clear_data_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            .show()
    }

    private fun applyRuntimeSettings() {
        GeckoConfig.applyRuntimeSettings(
            (application as OxideApplication).runtime,
            settings,
        )
    }

    private fun buildSearchEngineScreen(): Screen = Screen(R.string.settings_search_engine_title) {
        val engines = settings.searchEngines
        if (engines.any { it.isCustom }) {
            window.decorView.post { (application as OxideApplication).runtime }
        }
        buildList {
            for (engine in engines) {
                add(
                    Row.Choice(
                        titleText = engine.label(this@SettingsActivity),
                        selected = settings.searchEngine == engine,
                        iconRes = engine.iconRes,
                        iconUrl = if (engine.isCustom) engine.searchUrl else null,
                        onRemove = if (engines.size > 1) {
                            { confirmRemoveSearchEngine(engine) }
                        } else {
                            null
                        },
                        onClick = {
                            settings.searchEngine = engine
                            popAndRefresh()
                        },
                    ),
                )
            }
            add(
                Row.Action(
                    titleRes = R.string.search_engine_add_custom,
                    onClick = { showCustomSearchEngineDialog() },
                ),
            )
        }
    }

    private fun confirmRemoveSearchEngine(engine: SearchEngine) {
        OxideDialog(this)
            .setTitle(getString(R.string.search_engine_remove_title, engine.label(this)))
            .setMessage(R.string.search_engine_remove_message)
            .setNegativeButton(android.R.string.cancel)
            .setPositiveButton(R.string.search_engine_remove, destructive = true) {
                settings.removeSearchEngine(engine)
                render()
            }
            .show()
    }

    private fun showCustomSearchEngineDialog() {
        val nameInput = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
            hint = getString(R.string.search_engine_custom_name_hint)
            setSingleLine(true)
            setTextColor(color(R.color.glass_text_primary))
            setHintTextColor(color(R.color.glass_text_secondary))
        }
        val urlInput = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.search_engine_custom_url_hint)
            setSingleLine(true)
            setTextColor(color(R.color.glass_text_primary))
            setHintTextColor(color(R.color.glass_text_secondary))
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(nameInput)
            addView(urlInput)
        }
        val dialog = OxideDialog(this)
            .setTitle(R.string.search_engine_custom_title)
            .setView(container)
            .setNegativeButton(android.R.string.cancel)
        dialog.setPositiveButton(android.R.string.ok, dismissOnClick = false) {
            val engine = settings.addCustomSearchEngine(
                nameInput.text.toString(),
                urlInput.text.toString(),
            )
            if (engine == null) {
                Toast.makeText(
                    this,
                    R.string.search_engine_custom_invalid,
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                dialog.dismiss()
                render()
            }
        }
        dialog.show()
    }

    private fun buildTabCloseScreen(): Screen = Screen(R.string.settings_tabs_auto_close) {
        TabClosePolicy.entries.map { policy ->
            Row.Choice(
                titleRes = policy.labelRes,
                selected = settings.tabClosePolicy == policy,
                onClick = {
                    settings.tabClosePolicy = policy
                    popAndRefresh()
                },
            )
        }
    }

    private fun buildStartPageScreen(): Screen = Screen(R.string.settings_startup_title) {
        StartPageMode.entries.map { mode ->
            Row.Choice(
                titleRes = mode.labelRes,
                selected = settings.startPageMode == mode,
                onClick = {
                    settings.startPageMode = mode
                    popAndRefresh()
                },
            )
        }
    }

    private fun buildLanguageScreen(): Screen = Screen(R.string.settings_language_title) {
        AppLanguage.entries.map { language ->
            Row.Choice(
                titleRes = language.labelRes,
                selected = settings.language == language,
                onClick = {
                    if (settings.language != language) {
                        settings.language = language
                        applyRuntimeSettings()
                        recreate()
                    } else {
                        popAndRefresh()
                    }
                },
            )
        }
    }

    private fun popAndRefresh() {
        if (screens.size > 1) {
            screens.removeLast()
            render(forward = false, animate = true)
        } else {
            render()
        }
    }

    private fun requestDefaultBrowser(enable: Boolean) {
        if (!enable) {
            refreshToggles()
            return
        }
        val intent: Intent = DefaultBrowser.requestIntent(this) ?: run {
            refreshToggles()
            return
        }
        try {
            defaultBrowserLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.settings_default_browser_failed, Toast.LENGTH_SHORT).show()
            refreshToggles()
        }
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    // --- Row model --------------------------------------------------------

    private class Screen(val titleRes: Int, val rows: () -> List<Row>)

    private sealed class Row {
        class Section(val titleRes: Int) : Row()

        class Toggle(
            val titleRes: Int,
            val summaryRes: Int?,
            val checked: () -> Boolean,
            val onChange: (Boolean) -> Unit,
        ) : Row()

        class Value(
            val titleRes: Int,
            val value: () -> CharSequence,
            val onClick: () -> Unit,
        ) : Row()

        class Choice(
            val selected: Boolean,
            val onClick: () -> Unit,
            val titleRes: Int? = null,
            val titleText: CharSequence? = null,
            val summaryRes: Int? = null,
            val summaryText: CharSequence? = null,
            val iconRes: Int? = null,
            val iconUrl: String? = null,
            val onRemove: (() -> Unit)? = null,
        ) : Row()

        class Action(
            val titleRes: Int,
            val destructive: Boolean = false,
            val onClick: () -> Unit,
        ) : Row()

        class Info(val titleRes: Int, val value: CharSequence) : Row()

        class Permission(
            val iconRes: Int,
            val titleRes: Int,
            val status: () -> CharSequence,
            val statusIsError: () -> Boolean,
            val onClick: () -> Unit,
        ) : Row()

        class Slider(
            val titleRes: Int,
            val summaryRes: Int?,
            val value: () -> Int,
            val onChange: (Int) -> Unit,
        ) : Row()
    }
}
