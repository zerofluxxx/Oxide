package com.oxide.browser

import android.graphics.Color
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.CheckBox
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

    private val observer = ExtensionManager.Observer { render() }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            finishWithTransition()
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
            finishWithTransition()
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
        super.onDestroy()
    }

    // --- Extension list ---------------------------------------------------

    private fun render() {
        if (!::content.isInitialized) {
            return
        }
        val scrollY = scroll.scrollY
        content.removeAllViews()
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

        if (extensions.none { it.id == ExtensionDefaults.UBLOCK_ORIGIN_ID }) {
            content.addView(sectionHeader(R.string.extensions_section_install))
            content.addView(buildUblockCard())
        }

        if (scrollY > 0) {
            scroll.post { scroll.scrollTo(0, scrollY) }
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
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.extensions_remove_confirm_title, name))
            .setMessage(R.string.extensions_remove_confirm_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.extensions_remove) { _, _ ->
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
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(title, name))
            .setView(view)
            .setPositiveButton(positive, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        val session = PromptSession(dialog, onResult)
        activePrompt = session
        dialog.setOnDismissListener { session.complete(false, false) }
        dialog.setOnCancelListener { session.complete(false, false) }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                session.complete(true, technicalCheck?.isChecked == true)
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                session.complete(false, false)
                dialog.dismiss()
            }
        }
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
        val dialog: AlertDialog,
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
