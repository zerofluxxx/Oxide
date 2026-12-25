package com.oxide.browser

import android.os.Handler
import android.os.Looper
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/**
 * Owns Oxide's WebExtension state for the single GeckoRuntime:
 *
 * - installs, enables, disables and removes extensions through
 *   [WebExtensionController]
 * - answers install/update/optional permission prompts through a UI host
 * - keeps the default browser action delegate registered so extension popups
 *   can be opened on request
 *
 * All GeckoView extension APIs are called from the main thread.
 */
class ExtensionManager(private val app: OxideApplication) {

    fun interface Observer {
        fun onExtensionsChanged()
    }

    enum class PromptKind { INSTALL, UPDATE, OPTIONAL }

    interface PromptHost {
        fun showExtensionPrompt(
            kind: PromptKind,
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>,
            onResult: (permissionsGranted: Boolean, dataCollectionGranted: Boolean) -> Unit,
        )
    }

    interface PopupHost {
        /**
         * Attaches [session] to a visible popup shell. Returns false when no
         * popup can be shown right now; the manager then closes the session.
         */
        fun showExtensionPopup(extension: WebExtension, session: GeckoSession): Boolean
    }

    private lateinit var runtime: GeckoRuntime
    private var attached = false
    private var refreshGeneration = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    private val observers = LinkedHashSet<Observer>()
    private val extensions = ArrayList<WebExtension>()
    private val actions = HashMap<String, WebExtension.Action>()
    private var activeTabSession: GeckoSession? = null
    private var pendingInstall: ((Throwable?) -> Unit)? = null
    private var installingExtensionId: String? = null
    private val pendingUpdatePrompts = LinkedHashSet<String>()
    private var updateAllInProgress = false

    var promptHost: PromptHost? = null
        private set

    var popupHost: PopupHost? = null
        private set

    var installing: Boolean = false
        private set

    /** True once the first extension list has come back from Gecko. */
    var loaded: Boolean = false
        private set

    private val controller: WebExtensionController?
        get() {
            if (!attached) {
                // Creating the runtime also calls attach() on this manager.
                app.runtime
            }
            return if (attached) runtime.webExtensionController else null
        }

    private val promptDelegate = object : WebExtensionController.PromptDelegate {
        override fun onInstallPromptRequest(
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>,
        ): GeckoResult<WebExtension.PermissionPromptResponse> {
            val result = GeckoResult<WebExtension.PermissionPromptResponse>(mainHandler)
            mainHandler.post {
                if (installing) {
                    installingExtensionId = extension.id
                }
                var completed = false
                val complete: (WebExtension.PermissionPromptResponse) -> Unit = { response ->
                    if (!completed) {
                        completed = true
                        result.complete(response)
                    }
                }
                val host = promptHost
                if (host == null) {
                    complete(WebExtension.PermissionPromptResponse(false, false, false))
                    return@post
                }
                try {
                    host.showExtensionPrompt(
                        PromptKind.INSTALL,
                        extension,
                        permissions,
                        origins,
                        dataCollectionPermissions,
                    ) { granted, dataGranted ->
                        complete(
                            WebExtension.PermissionPromptResponse(
                                granted,
                                ExtensionDefaults.ALLOW_IN_PRIVATE_BROWSING,
                                granted && dataGranted,
                            ),
                        )
                    }
                } catch (_: Exception) {
                    complete(WebExtension.PermissionPromptResponse(false, false, false))
                }
            }
            return result
        }

        override fun onUpdatePrompt(
            extension: WebExtension,
            newPermissions: Array<String>,
            newOrigins: Array<String>,
            newDataCollectionPermissions: Array<String>,
        ): GeckoResult<AllowOrDeny> = askAllowOrDeny(
            PromptKind.UPDATE,
            extension,
            newPermissions,
            newOrigins,
            newDataCollectionPermissions,
        )

        override fun onOptionalPrompt(
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>,
        ): GeckoResult<AllowOrDeny> = askAllowOrDeny(
            PromptKind.OPTIONAL,
            extension,
            permissions,
            origins,
            dataCollectionPermissions,
        )
    }

    private fun askAllowOrDeny(
        kind: PromptKind,
        extension: WebExtension,
        permissions: Array<String>,
        origins: Array<String>,
        dataCollectionPermissions: Array<String>,
    ): GeckoResult<AllowOrDeny> {
        val result = GeckoResult<AllowOrDeny>(mainHandler)
        mainHandler.post {
            var completed = false
            val complete: (AllowOrDeny) -> Unit = { answer ->
                if (!completed) {
                    completed = true
                    result.complete(answer)
                }
            }
            val host = promptHost
            if (host == null) {
                if (kind == PromptKind.UPDATE &&
                    pendingUpdatePrompts.add(extension.id)
                ) {
                    ExtensionUpdateNotifier.showPermissionNeeded(app, extension)
                }
                complete(AllowOrDeny.DENY)
                return@post
            }
            try {
                host.showExtensionPrompt(
                    kind,
                    extension,
                    permissions,
                    origins,
                    dataCollectionPermissions,
                ) { granted, _ ->
                    complete(if (granted) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
                }
            } catch (_: Exception) {
                complete(AllowOrDeny.DENY)
            }
        }
        return result
    }

    private val addonManagerDelegate = object : WebExtensionController.AddonManagerDelegate {
        override fun onInstalled(extension: WebExtension) = refresh()

        override fun onEnabled(extension: WebExtension) = refresh()

        override fun onDisabled(extension: WebExtension) = refresh()

        override fun onUninstalled(extension: WebExtension) {
            actions.remove(extension.id)
            pendingUpdatePrompts.remove(extension.id)
            if (extensions.removeAll { it.id == extension.id }) {
                notifyObservers()
            }
            refresh()
        }

        override fun onOptionalPermissionsChanged(extension: WebExtension) = refresh()

        override fun onInstallationFailed(
            extension: WebExtension?,
            installException: WebExtension.InstallException,
        ) {
            val pendingId = installingExtensionId
            val relatesToPendingInstall = installing &&
                if (pendingId != null) {
                    extension == null || extension.id == pendingId
                } else {
                    extension == null
                }
            if (relatesToPendingInstall) {
                // The addon manager delegate can report the failure before the
                // install() result errors; finish once and let the result
                // callback become a no-op.
                finishInstall(installException)
            } else {
                refresh()
            }
        }

        override fun onReady(extension: WebExtension) = refresh()
    }

    private val actionDelegate = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(
            extension: WebExtension,
            session: GeckoSession?,
            action: WebExtension.Action,
        ) {
            if (session != null) {
                return
            }
            val previous = actions.put(extension.id, action)
            if (previous == null || previous.enabled != action.enabled) {
                notifyObservers()
            }
        }

        override fun onTogglePopup(
            extension: WebExtension,
            action: WebExtension.Action,
        ): GeckoResult<GeckoSession>? = createPopup(extension)

        override fun onOpenPopup(
            extension: WebExtension,
            action: WebExtension.Action,
        ): GeckoResult<GeckoSession>? = createPopup(extension)
    }

    fun attach(runtime: GeckoRuntime) {
        if (attached) {
            return
        }
        this.runtime = runtime
        attached = true
        val controller = runtime.webExtensionController
        controller.setPromptDelegate(promptDelegate)
        controller.setAddonManagerDelegate(addonManagerDelegate)
        refresh()
    }

    fun addObserver(observer: Observer) {
        observers.add(observer)
    }

    fun removeObserver(observer: Observer) {
        observers.remove(observer)
    }

    fun setPromptHost(host: PromptHost) {
        promptHost = host
        if (pendingUpdatePrompts.isNotEmpty()) {
            mainHandler.post {
                if (promptHost !== host) {
                    return@post
                }
                ExtensionUpdateNotifier.clear(app)
                retryPendingUpdatePrompts()
            }
        }
    }

    private fun retryPendingUpdatePrompts() {
        val id = pendingUpdatePrompts.firstOrNull() ?: return
        pendingUpdatePrompts.remove(id)
        val extension = findExtension(id)
        if (extension == null) {
            retryPendingUpdatePrompts()
            return
        }
        update(extension) { retryPendingUpdatePrompts() }
    }

    fun clearPromptHost(host: PromptHost) {
        if (promptHost === host) {
            promptHost = null
        }
    }

    fun setPopupHost(host: PopupHost) {
        popupHost = host
    }

    fun clearPopupHost(host: PopupHost) {
        if (popupHost === host) {
            popupHost = null
        }
    }

    fun installedExtensions(): List<WebExtension> = extensions.toList()

    fun findExtension(id: String): WebExtension? = extensions.firstOrNull { it.id == id }

    fun actionFor(extension: WebExtension): WebExtension.Action? = actions[extension.id]

    /**
     * Tells Gecko which browser tab is in front. Extension APIs such as
     * tabs.query({active: true}) and browser action popups resolve against
     * the active tab, so the browser keeps this in sync whenever the selected
     * tab changes.
     */
    fun setTabActive(session: GeckoSession, active: Boolean) {
        if (active) {
            activeTabSession = session
        } else if (activeTabSession === session) {
            activeTabSession = null
        }
        dispatchTabActive(session, active)
    }

    /**
     * Re-announces the active tab before an action click. The first
     * announcement can be sent while Gecko is still setting up the session's
     * window, and action clicks need an active tab to succeed.
     */
    fun reassertActiveTab() {
        val session = activeTabSession ?: return
        if (session.isOpen) {
            dispatchTabActive(session, true)
        }
    }

    private fun dispatchTabActive(session: GeckoSession, active: Boolean) {
        val controller = controller ?: return
        try {
            controller.setTabActive(session, active)
        } catch (_: Exception) {
        }
    }

    fun refresh() {
        val controller = controller ?: return
        val generation = ++refreshGeneration
        controller.list().accept(
            { list ->
                if (list != null && generation == refreshGeneration) {
                    applyExtensions(list)
                }
            },
            {
                // Do not leave the extensions page on an endless spinner if the
                // very first listing fails.
                if (generation == refreshGeneration && !loaded) {
                    loaded = true
                    notifyObservers()
                }
            },
        )
    }

    private fun applyExtensions(list: List<WebExtension>) {
        extensions.clear()
        extensions.addAll(list)
        loaded = true
        val ids = list.mapTo(HashSet()) { it.id }
        actions.keys.retainAll(ids)
        for (extension in list) {
            register(extension)
        }
        notifyObservers()
    }

    private fun register(extension: WebExtension) {
        if (!extension.metaData.enabled) {
            actions.remove(extension.id)
            return
        }
        // Re-attaching makes GeckoView replay the current browser action, so
        // the popup button shows up as soon as the extension is ready.
        extension.setActionDelegate(actionDelegate)
    }

    private fun createPopup(extension: WebExtension): GeckoResult<GeckoSession>? {
        val host = popupHost ?: return null
        if (!attached) {
            return null
        }
        val session = try {
            GeckoSession(
                GeckoSessionSettings.Builder()
                    .usePrivateMode(false)
                    .suspendMediaWhenInactive(true)
                    .useTrackingProtection(GeckoConfig.useTrackingProtection(app.settings))
                    .build(),
            )
        } catch (_: Exception) {
            return null
        }
        try {
            session.open(runtime)
            if (!host.showExtensionPopup(extension, session)) {
                closeQuietly(session)
                return null
            }
        } catch (_: Exception) {
            closeQuietly(session)
            return null
        }
        return GeckoResult.fromValue(session)
    }

    private fun closeQuietly(session: GeckoSession) {
        try {
            session.close()
        } catch (_: Exception) {
        }
    }

    fun install(uri: String, onFinished: (Throwable?) -> Unit = {}) {
        if (installing) {
            onFinished(IllegalStateException("Extension installation already in progress"))
            return
        }
        val controller = controller
        if (controller == null) {
            onFinished(IllegalStateException("Extensions are not available"))
            return
        }
        installing = true
        pendingInstall = onFinished
        installingExtensionId = null
        notifyObservers()
        try {
            controller.install(uri, WebExtensionController.INSTALLATION_METHOD_MANAGER).accept(
                { extension ->
                    if (extension == null) {
                        finishInstall(null)
                        return@accept
                    }
                    upsert(extension)
                    register(extension)
                    // Extensions stay out of private tabs unless the user turns
                    // that on per extension. This call also reloads the
                    // extension, which replays its browser action.
                    try {
                        controller.setAllowedInPrivateBrowsing(
                            extension,
                            ExtensionDefaults.ALLOW_IN_PRIVATE_BROWSING,
                        ).accept(
                            { updated ->
                                if (updated != null) {
                                    upsert(updated)
                                    register(updated)
                                }
                                finishInstall(null)
                            },
                            { finishInstall(null) },
                        )
                    } catch (_: Exception) {
                        finishInstall(null)
                    }
                },
                { error -> finishInstall(error) },
            )
        } catch (error: Exception) {
            finishInstall(error)
        }
    }

    private fun replaceLocal(extension: WebExtension) {
        val index = extensions.indexOfFirst { it.id == extension.id }
        if (index >= 0) {
            extensions[index] = extension
        } else {
            extensions.add(extension)
        }
        loaded = true
    }

    private fun upsert(extension: WebExtension) {
        replaceLocal(extension)
        notifyObservers()
    }

    private fun finishInstall(error: Throwable?) {
        if (!installing) {
            return
        }
        installing = false
        installingExtensionId = null
        val callback = pendingInstall
        pendingInstall = null
        refresh()
        notifyObservers()
        callback?.invoke(error)
    }

    fun setEnabled(
        extension: WebExtension,
        enabled: Boolean,
        onFinished: (Throwable?) -> Unit = {},
    ) {
        val controller = controller
        if (controller == null) {
            onFinished(IllegalStateException("Extensions are not available"))
            return
        }
        val operation = try {
            if (enabled) {
                controller.enable(extension, WebExtensionController.EnableSource.USER)
            } else {
                controller.disable(extension, WebExtensionController.EnableSource.USER)
            }
        } catch (error: Exception) {
            refresh()
            onFinished(error)
            return
        }
        operation.accept(
            { updated ->
                if (updated != null) {
                    replaceLocal(updated)
                    register(updated)
                }
                refresh()
                onFinished(null)
            },
            { error ->
                refresh()
                onFinished(error)
            },
        )
    }

    fun setAllowedInPrivateBrowsing(
        extension: WebExtension,
        allowed: Boolean,
        onFinished: (Throwable?) -> Unit = {},
    ) {
        val controller = controller
        if (controller == null) {
            onFinished(IllegalStateException("Extensions are not available"))
            return
        }
        val operation = try {
            controller.setAllowedInPrivateBrowsing(extension, allowed)
        } catch (error: Exception) {
            refresh()
            onFinished(error)
            return
        }
        operation.accept(
            { updated ->
                if (updated != null) {
                    replaceLocal(updated)
                    register(updated)
                }
                refresh()
                onFinished(null)
            },
            { error ->
                refresh()
                onFinished(error)
            },
        )
    }

    fun uninstall(extension: WebExtension, onFinished: (Throwable?) -> Unit = {}) {
        val controller = controller
        if (controller == null) {
            onFinished(IllegalStateException("Extensions are not available"))
            return
        }
        val operation = try {
            controller.uninstall(extension)
        } catch (error: Exception) {
            refresh()
            onFinished(error)
            return
        }
        operation.accept(
            { _ ->
                actions.remove(extension.id)
                extensions.removeAll { it.id == extension.id }
                notifyObservers()
                refresh()
                onFinished(null)
            },
            { error ->
                refresh()
                onFinished(error)
            },
        )
    }

    fun update(extension: WebExtension, onFinished: (Throwable?) -> Unit = {}) {
        val controller = controller
        if (controller == null) {
            onFinished(IllegalStateException("Extensions are not available"))
            return
        }
        val operation = try {
            controller.update(extension)
        } catch (error: Exception) {
            refresh()
            onFinished(error)
            return
        }
        operation.accept(
            { updated ->
                pendingUpdatePrompts.remove(extension.id)
                if (updated != null) {
                    replaceLocal(updated)
                    register(updated)
                }
                refresh()
                onFinished(null)
            },
            { error ->
                refresh()
                onFinished(error)
            },
        )
    }

    /** Updates every user-installed extension in turn. Runs on the main thread. */
    fun updateAll(onFinished: (checked: Int, failed: Int) -> Unit) {
        val controller = controller
        if (controller == null) {
            onFinished(0, 1)
            return
        }
        if (updateAllInProgress) {
            onFinished(0, 0)
            return
        }
        updateAllInProgress = true
        fun finish(checked: Int, failed: Int) {
            updateAllInProgress = false
            onFinished(checked, failed)
        }
        try {
            controller.list().accept(
                { list ->
                    val targets = list.orEmpty().filter { !it.isBuiltIn }
                    if (targets.isEmpty()) {
                        finish(0, 0)
                        return@accept
                    }
                    var checked = 0
                    var failed = 0
                    fun next(index: Int) {
                        if (index >= targets.size) {
                            finish(checked, failed)
                            return
                        }
                        update(targets[index]) { error ->
                            if (error == null) checked++ else failed++
                            next(index + 1)
                        }
                    }
                    next(0)
                },
                { finish(0, 1) },
            )
        } catch (_: Exception) {
            finish(0, 1)
        }
    }

    private fun notifyObservers() {
        for (observer in observers.toList()) {
            observer.onExtensionsChanged()
        }
    }
}
