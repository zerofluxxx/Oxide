package com.oxide.browser

import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Shows either local history or local bookmarks. Tapping an entry returns its
 * URL to the browser; the trash button deletes it from the local store.
 */
class LibraryActivity : ComponentActivity() {

    private lateinit var titleView: TextView
    private lateinit var clearButton: ImageButton
    private lateinit var emptyView: TextView
    private lateinit var adapter: LibraryAdapter

    private lateinit var mode: String
    private val rows = ArrayList<LibraryRow>()

    private val history: HistoryStore
        get() = (application as OxideApplication).history
    private val bookmarks: BookmarkStore
        get() = (application as OxideApplication).bookmarks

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
        titleView = findViewById(R.id.library_title)
        clearButton = findViewById(R.id.library_clear)
        emptyView = findViewById(R.id.library_empty)
        val list = findViewById<RecyclerView>(R.id.library_list)

        titleView.setText(
            if (mode == MODE_BOOKMARKS) R.string.bookmarks_title else R.string.history_title,
        )
        emptyView.setText(
            if (mode == MODE_BOOKMARKS) R.string.bookmarks_empty else R.string.history_empty,
        )
        clearButton.visibility = if (mode == MODE_HISTORY) View.VISIBLE else View.GONE
        if (mode == MODE_HISTORY) {
            clearButton.setOnClickListener { confirmClearHistory() }
        }

        findViewById<View>(R.id.library_back).setOnClickListener { finish() }

        adapter = LibraryAdapter()
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            applyEdgeToEdgeInsets(root)
        }
        reload()
    }

    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized) {
            reload()
        }
    }

    private fun reload() {
        rows.clear()
        if (mode == MODE_BOOKMARKS) {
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
        } else {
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
        adapter.notifyDataSetChanged()
        emptyView.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun delete(row: LibraryRow) {
        when (val source = row.source) {
            is BookmarkEntry -> bookmarks.remove(source)
            is HistoryEntry -> history.remove(source)
        }
        reload()
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(this)
            .setTitle(R.string.clear_history_confirm_title)
            .setMessage(R.string.clear_history_confirm_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.clear_data_confirm) { _, _ ->
                history.clear()
                reload()
                Toast.makeText(this, R.string.history_cleared, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun openUrl(url: String) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, url))
        finish()
    }

    private fun applyEdgeToEdgeInsets(root: View) {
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
        private val deleteButton: ImageButton = itemView.findViewById(R.id.library_item_delete)

        fun bind(row: LibraryRow) {
            title.text = row.title
            url.text = row.url
            val relative = DateUtils.getRelativeTimeSpanString(
                row.timestamp,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            )
            time.text = relative
            FaviconLoader.load(favicon, row.url, false, R.drawable.ic_globe)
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

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_URL = "url"
        const val MODE_HISTORY = "history"
        const val MODE_BOOKMARKS = "bookmarks"
    }
}
