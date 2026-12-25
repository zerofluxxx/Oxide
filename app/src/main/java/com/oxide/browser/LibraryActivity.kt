package com.oxide.browser

import android.content.ActivityNotFoundException
import android.content.res.ColorStateList
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Shows local history, bookmarks, or completed downloads. Tapping a history or
 * bookmark entry returns its URL to the browser; tapping a download opens the
 * saved file. The trash button removes the entry (and the file for downloads).
 */
class LibraryActivity : OxideActivity() {

    private lateinit var titleView: TextView
    private lateinit var emptyContainer: FrameLayout
    private lateinit var filters: View
    private lateinit var chips: LinearLayout
    private lateinit var adapter: LibraryAdapter

    private lateinit var mode: String
    private var downloadFilter = DownloadFilter.ALL
    private val rows = ArrayList<LibraryRow>()

    private enum class DownloadFilter(@StringRes val labelRes: Int) {
        ALL(R.string.download_filter_all),
        RUNNING(R.string.download_filter_running),
        COMPLETED(R.string.download_filter_completed),
    }

    private val settings: SettingsStore
        get() = (application as OxideApplication).settings
    private val history: HistoryStore
        get() = (application as OxideApplication).history
    private val bookmarks: BookmarkStore
        get() = (application as OxideApplication).bookmarks
    private val downloads: DownloadStore
        get() = (application as OxideApplication).downloads
    private val downloadController: DownloadController
        get() = (application as OxideApplication).downloadController
    private val downloadListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed && mode == MODE_DOWNLOADS) {
                reload()
            }
        }
    }

    private data class LibraryRow(
        val title: String,
        val url: String,
        val timestamp: Long,
        val source: Any,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_library)

        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_HISTORY

        val root = findViewById<View>(R.id.library_root)
        titleView = findViewById(R.id.glass_header_title)
        emptyContainer = findViewById(R.id.library_empty_container)
        filters = findViewById(R.id.library_filters)
        chips = findViewById(R.id.library_chips)
        val list = findViewById<RecyclerView>(R.id.library_list)

        val title = getString(
            when (mode) {
                MODE_BOOKMARKS -> R.string.bookmarks_title
                MODE_DOWNLOADS -> R.string.downloads
                else -> R.string.history_title
            },
        )
        GlassUi.setupWindow(this, root)
        GlassUi.bindHeader(
            findViewById(R.id.library_header),
            title,
            ::finish,
            actionDescription = if (mode == MODE_HISTORY) R.string.action_clear_history else null,
            actionIcon = if (mode == MODE_HISTORY) R.drawable.ic_delete else null,
            onAction = if (mode == MODE_HISTORY) ::confirmClearBrowsingData else null,
        )

        emptyContainer.addView(
            GlassUi.emptyState(
                this,
                getString(
                    when (mode) {
                        MODE_BOOKMARKS -> R.string.bookmarks_empty
                        MODE_DOWNLOADS -> R.string.downloads_empty
                        else -> R.string.history_empty
                    },
                ),
                when (mode) {
                    MODE_BOOKMARKS -> R.drawable.ic_star
                    MODE_DOWNLOADS -> R.drawable.ic_download
                    else -> R.drawable.ic_history
                },
            ),
        )

        if (mode == MODE_DOWNLOADS) {
            filters.visibility = View.VISIBLE
            for (filter in DownloadFilter.entries) {
                val chip = GlassUi.chip(this, getString(filter.labelRes), filter == downloadFilter)
                chip.setOnClickListener {
                    downloadFilter = filter
                    bindChips()
                    reload()
                }
                chips.addView(chip)
            }
        }

        adapter = LibraryAdapter()
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        reload()
        val pendingInstall = intent.getStringExtra(EXTRA_INSTALL_URI)
        if (!pendingInstall.isNullOrEmpty()) {
            intent.removeExtra(EXTRA_INSTALL_URI)
            if (mode == MODE_DOWNLOADS) {
                window.decorView.post { installApk(Uri.parse(pendingInstall)) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized) {
            reload()
        }
        if (mode == MODE_DOWNLOADS) {
            downloads.addListener(downloadListener)
        }
    }

    override fun onPause() {
        if (mode == MODE_DOWNLOADS) {
            downloads.removeListener(downloadListener)
        }
        super.onPause()
    }

    private fun bindChips() {
        for (index in DownloadFilter.entries.indices) {
            val selected = DownloadFilter.entries[index] == downloadFilter
            chips.getChildAt(index).setBackgroundResource(
                if (selected) R.drawable.bg_glass_chip_active else R.drawable.bg_glass_chip,
            )
        }
    }

    private fun reload() {
        rows.clear()
        when (mode) {
            MODE_BOOKMARKS -> {
                for (bookmark in bookmarks.all()) {
                    rows.add(
                        LibraryRow(
                            title = bookmark.title.ifBlank { bookmark.url },
                            url = bookmark.url,
                            timestamp = bookmark.createdAt,
                            source = bookmark,
                        ),
                    )
                }
            }
            MODE_DOWNLOADS -> {
                for (entry in downloads.all()) {
                    val included = when (downloadFilter) {
                        DownloadFilter.ALL -> true
                        DownloadFilter.RUNNING -> entry.status == DownloadStatus.RUNNING ||
                            entry.status == DownloadStatus.PAUSED
                        DownloadFilter.COMPLETED -> entry.status == DownloadStatus.COMPLETED
                    }
                    if (included) {
                        rows.add(
                            LibraryRow(
                                title = entry.name,
                                url = downloadStatusText(entry),
                                timestamp = entry.downloadedAt,
                                source = entry,
                            ),
                        )
                    }
                }
            }
            else -> {
                for (entry in history.all()) {
                    rows.add(
                        LibraryRow(
                            title = entry.title.ifBlank { entry.url },
                            url = entry.url,
                            timestamp = entry.visitedAt,
                            source = entry,
                        ),
                    )
                }
            }
        }
        adapter.notifyDataSetChanged()
        emptyContainer.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun delete(row: LibraryRow) {
        when (val source = row.source) {
            is BookmarkEntry -> bookmarks.remove(source)
            is HistoryEntry -> history.remove(source)
            is DownloadEntry -> downloadController.delete(source)
        }
        reload()
    }

    private fun downloadStatusText(entry: DownloadEntry): String = when (entry.status) {
        DownloadStatus.RUNNING -> if (entry.size > 0L) {
            val percent = ((entry.downloaded * 100) / entry.size).toInt().coerceIn(0, 100)
            getString(
                R.string.download_progress_size,
                Formatter.formatShortFileSize(this, entry.downloaded),
                Formatter.formatShortFileSize(this, entry.size),
                percent,
            )
        } else {
            getString(
                R.string.download_progress_unknown_bytes,
                Formatter.formatShortFileSize(this, entry.downloaded),
            )
        }
        DownloadStatus.PAUSED -> when {
            entry.downloaded <= 0L -> getString(R.string.download_paused)
            entry.size > 0L -> {
                val percent = ((entry.downloaded * 100) / entry.size).toInt().coerceIn(0, 100)
                getString(
                    R.string.download_paused_size,
                    Formatter.formatShortFileSize(this, entry.downloaded),
                    Formatter.formatShortFileSize(this, entry.size),
                    percent,
                )
            }
            else -> getString(
                R.string.download_paused_unknown_bytes,
                Formatter.formatShortFileSize(this, entry.downloaded),
            )
        }
        DownloadStatus.COMPLETED -> getString(
            R.string.download_completed_with_size,
            Formatter.formatShortFileSize(this, entry.size),
        )
        DownloadStatus.FAILED -> getString(R.string.download_failed)
    }

    private fun openDownload(entry: DownloadEntry) {
        if (entry.uri.isBlank()) {
            Toast.makeText(this, R.string.download_open_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val uri = Uri.parse(entry.uri)
        if (isApkDownload(entry.name, entry.mimeType)) {
            installApk(uri)
            return
        }
        val intent = downloadChooserIntent(
            uri,
            entry.name,
            entry.mimeType,
            getString(R.string.download_open_with),
        )
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.download_open_failed, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.download_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun installApk(uri: Uri) {
        if (!packageManager.canRequestPackageInstalls()) {
            OxideDialog(this)
                .setTitle(R.string.download_install_permission_title)
                .setMessage(R.string.download_install_permission_message)
                .setNegativeButton(android.R.string.cancel)
                .setPositiveButton(R.string.download_install_permission_open) {
                    openInstallPermissionSettings()
                }
                .show()
            return
        }
        ApkInstaller.install(this, uri)
    }

    private fun openInstallPermissionSettings() {
        val packageUri = Uri.parse("package:$packageName")
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
        } catch (_: ActivityNotFoundException) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
            }
        }
    }

    private fun confirmClearBrowsingData() {
        val types = settings.clearDataTypes
        if (types.isEmpty()) {
            Toast.makeText(this, R.string.settings_clear_data_none, Toast.LENGTH_SHORT).show()
            return
        }
        OxideDialog(this)
            .setTitle(R.string.settings_clear_data_confirm_title)
            .setMessage(R.string.settings_clear_data_confirm_message)
            .setNegativeButton(android.R.string.cancel)
            .setPositiveButton(R.string.clear_data_confirm, destructive = true) {
                BrowsingDataCleaner.clear(this, types) { success ->
                    Toast.makeText(
                        this,
                        if (success) R.string.clear_data_done else R.string.clear_data_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                    reload()
                }
            }
            .show()
    }

    private fun openUrl(url: String) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, url))
        finish()
    }

    private inner class LibraryAdapter : RecyclerView.Adapter<LibraryViewHolder>() {

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LibraryViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_library, parent, false)
            return LibraryViewHolder(view)
        }

        override fun onBindViewHolder(holder: LibraryViewHolder, position: Int) {
            holder.bind(rows[position])
        }
    }

    private inner class LibraryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {

        private val favicon: ImageView = itemView.findViewById(R.id.library_favicon)
        private val title: TextView = itemView.findViewById(R.id.library_item_title)
        private val url: TextView = itemView.findViewById(R.id.library_item_url)
        private val time: TextView = itemView.findViewById(R.id.library_item_time)
        private val progress: ProgressBar = itemView.findViewById(R.id.library_progress)
        private val actionButton: ImageButton = itemView.findViewById(R.id.library_item_action)
        private val deleteButton: ImageButton = itemView.findViewById(R.id.library_item_delete)

        fun bind(row: LibraryRow) {
            itemView.isClickable = true
            title.text = row.title
            url.text = row.url
            val relative = DateUtils.getRelativeTimeSpanString(
                row.timestamp,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            )
            time.text = relative
            if (mode == MODE_DOWNLOADS) {
                val entry = row.source as? DownloadEntry
                val running = entry?.status == DownloadStatus.RUNNING
                val canResume = entry?.canResume == true
                if (entry != null) {
                    favicon.imageTintList = null
                    favicon.setImageDrawable(
                        DownloadFileIcons.drawable(entry.name, entry.mimeType),
                    )
                } else {
                    favicon.imageTintList = ColorStateList.valueOf(
                        GlassUi.color(itemView.context, R.color.glass_teal),
                    )
                    favicon.setImageResource(R.drawable.ic_download)
                }
                progress.visibility = if (running) View.VISIBLE else View.GONE
                if (running) {
                    progress.isIndeterminate = entry?.size == 0L
                    progress.progress = if (entry != null && entry.size > 0L) {
                        ((entry.downloaded * 100) / entry.size).toInt().coerceIn(0, 100)
                    } else {
                        0
                    }
                }
                if (entry != null && (running || canResume)) {
                    actionButton.visibility = View.VISIBLE
                    actionButton.setImageResource(
                        if (running) R.drawable.ic_stop else R.drawable.ic_resume,
                    )
                    actionButton.contentDescription = itemView.context.getString(
                        if (running) {
                            R.string.action_pause_download
                        } else {
                            R.string.action_resume_download
                        },
                    )
                    actionButton.setOnClickListener {
                        if (running) {
                            downloadController.pause(entry.id)
                        } else {
                            downloadController.resume(entry.id)
                        }
                    }
                } else {
                    actionButton.visibility = View.GONE
                    actionButton.setOnClickListener(null)
                }
                deleteButton.setImageResource(R.drawable.ic_delete)
                deleteButton.contentDescription = itemView.context.getString(
                    R.string.action_delete_download,
                )
                itemView.setOnClickListener {
                    if (entry != null && entry.status == DownloadStatus.COMPLETED) {
                        openDownload(entry)
                    }
                }
                deleteButton.setOnClickListener {
                    if (entry != null) {
                        delete(row)
                    }
                }
            } else {
                progress.visibility = View.GONE
                actionButton.visibility = View.GONE
                actionButton.setOnClickListener(null)
                FaviconLoader.load(
                    favicon,
                    row.url,
                    false,
                    if (mode == MODE_BOOKMARKS) R.drawable.ic_star else R.drawable.ic_globe,
                )
                deleteButton.setImageResource(R.drawable.ic_delete)
                deleteButton.contentDescription = itemView.context.getString(
                    if (mode == MODE_BOOKMARKS) {
                        R.string.action_delete_bookmark
                    } else {
                        R.string.action_delete_history_entry
                    },
                )
                itemView.setOnClickListener { openUrl(row.url) }
                deleteButton.setOnClickListener { delete(row) }
            }
        }
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_URL = "url"
        const val EXTRA_INSTALL_URI = "install_uri"
        const val MODE_HISTORY = "history"
        const val MODE_BOOKMARKS = "bookmarks"
        const val MODE_DOWNLOADS = "downloads"
    }
}
