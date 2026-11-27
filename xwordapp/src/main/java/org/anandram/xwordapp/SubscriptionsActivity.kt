package org.anandram.xwordapp

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SubscriptionsActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "Subscriptions"
    }

    private lateinit var subscriptions: MutableList<Subscription>
    private lateinit var downloadButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_subscriptions)
        applySystemBarInsets()

        title = getString(R.string.subscriptions)

        SubscriptionManager.init(this)
        PuzzleManager.init(this)
        CredentialStore.init(this)

        subscriptions = SubscriptionManager.getSubscriptions().toMutableList()
        FirebaseStats.setCustomKey("num_subscriptions_enabled",
                subscriptions.count { it.enabled }.toLong())

        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val listView = findViewById<ListView>(R.id.subscription_list)
        listView.adapter = SubscriptionAdapter(this, subscriptions)

        downloadButton = findViewById(R.id.btn_download)
        downloadButton.setOnClickListener { download() }
    }

    override fun onPause() {
        super.onPause()
        SubscriptionManager.saveSubscriptions(subscriptions)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun shouldSkip(subscription: Subscription, today: String): Boolean {
        return subscription.isSkipped(today)
    }

    private fun download() {
        val enabled = subscriptions.filter { it.enabled }
        if (enabled.isEmpty()) {
            Toast.makeText(this, R.string.no_subscriptions_enabled, Toast.LENGTH_SHORT).show()
            return
        }
        FirebaseStats.setCustomKey("num_subscriptions_enabled", enabled.size.toLong())

        downloadButton.isEnabled = false
        downloadButton.text = getString(R.string.downloading)

        var count = 0
        PuzzleManager.onPuzzleAdded = {
            runOnUiThread {
                downloadButton.text = getString(R.string.downloading_count, ++count)
            }
        }

        val trace = FirebaseStats.startTrace(FirebaseStats.TRACE_SUBSCRIPTION_DOWNLOAD)
        FirebaseStats.log("download_sweep_start")
        Thread {
            try {
                var total = 0
                FirebaseStats.log("download_sweep_start")
                val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                for (subscription in enabled) {
                    if (shouldSkip(subscription, today)) continue
                    val sourceKey = SubscriptionSweep.sourceToken(subscription)
                    if (sourceKey != null && FirebaseStats.isSourceDisabled(sourceKey)) {
                        FirebaseStats.log("downloaded_skipped_disabled $sourceKey")
                        continue
                    }
                    if (!subscription.isDownloadable(CredentialStore.has(subscription.name))) continue
                    FirebaseStats.log("download_sweep_source ${sourceKey ?: "generic"}")
                    // The sweep logs `subscription_download` itself (token-keyed);
                    // logging it again here double-counted every manual download.
                    total += SubscriptionSweep.downloadFromSubscription(subscription)
                    // Stamp only after the sweep returns so an interrupted
                    // one-time backfill is still due on the next launch.
                    SubscriptionManager.markDownloadStarted(subscription.name, today)
                    val index = subscriptions.indexOfFirst { it.name == subscription.name }
                    if (index >= 0) {
                        subscriptions[index] = subscriptions[index].copy(lastDownloadDate = today)
                    }
                }

                runOnUiThread { showDownloadResult(total) }
            } finally {
                runOnUiThread {
                    PuzzleManager.onPuzzleAdded = null
                    downloadButton.isEnabled = true
                    downloadButton.text = getString(R.string.download)
                }
                FirebaseStats.stopTrace(trace)
            }
        }.start()
    }

    private fun showDownloadResult(count: Int) {
        val message = if (count > 0) {
            getString(R.string.downloaded_puzzles, count)
        } else {
            getString(R.string.no_puzzles_found)
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private class SubscriptionAdapter(
            context: Context,
            private val subscriptions: MutableList<Subscription>) : BaseAdapter() {

        private val inflater = LayoutInflater.from(context)
        private val rows = mutableListOf<Row>()

        private sealed class Row
        private class HeaderRow(val title: String) : Row()
        private class SubscriptionRow(val subscription: Subscription) : Row()

        init {
            rebuild()
        }

        private fun rebuild() {
            rows.clear()
            val groups = subscriptions.groupBy { it.fetchFrequency }
            val orderedKeys = listOf("One-Time", "Weekly", "Daily", "Weekdays")
                    .filter { groups.containsKey(it) }
            val keys = orderedKeys + (groups.keys - orderedKeys.toSet())
            for (key in keys) {
                rows.add(HeaderRow(key))
                rows.addAll(groups.getValue(key).map { SubscriptionRow(it) })
            }
        }

        override fun getCount(): Int = rows.size

        override fun getItem(position: Int): Any = rows[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getViewTypeCount(): Int = 2

        override fun getItemViewType(position: Int): Int =
                if (rows[position] is HeaderRow) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = rows[position]
            if (row is HeaderRow) {
                val view = convertView ?: inflater
                        .inflate(R.layout.item_section_header, parent, false)
                view.findViewById<TextView>(R.id.section_title).text = row.title
                return view
            }

            val subscription = (row as SubscriptionRow).subscription
            val view = convertView ?: inflater
                    .inflate(R.layout.item_subscription, parent, false)

            val checkbox = view.findViewById<CheckBox>(R.id.subscription_enabled)
            checkbox.setOnCheckedChangeListener(null)

            val credsButton = view.findViewById<Button>(R.id.subscription_credentials)
            val hasCreds = CredentialStore.has(subscription.name)
            if (subscription.needCreds) {
                credsButton.visibility = View.VISIBLE
                credsButton.setOnClickListener {
                    showCredentialsDialog(subscription)
                }
            } else {
                credsButton.visibility = View.GONE
                credsButton.setOnClickListener(null)
            }

            val enableable = subscription.isEnableable(hasCreds)
            checkbox.isEnabled = enableable
            checkbox.isChecked = subscription.enabled && enableable
            checkbox.setOnCheckedChangeListener { _, isChecked ->
                val index = subscriptions.indexOfFirst { it.name == subscription.name }
                if (index >= 0) {
                    subscriptions[index] = subscription.copy(enabled = isChecked)
                    FirebaseStats.setCustomKey("num_subscriptions_enabled",
                            subscriptions.count { it.enabled }.toLong())
                    rebuild()
                    notifyDataSetChanged()
                }
            }

            view.findViewById<TextView>(R.id.subscription_name).text = subscription.name
            view.findViewById<TextView>(R.id.subscription_url).text = subscription.url

            return view
        }

        private fun showCredentialsDialog(subscription: Subscription) {
            val context = inflater.context
            val view = LayoutInflater.from(context)
                    .inflate(R.layout.dialog_credentials, null)
            val usernameEdit = view.findViewById<EditText>(R.id.credential_username)
            val passwordEdit = view.findViewById<EditText>(R.id.credential_password)

            CredentialStore.get(subscription.name)?.let { (username, password) ->
                usernameEdit.setText(username)
                passwordEdit.setText(password)
            }

            AlertDialog.Builder(context)
                    .setTitle(R.string.credentials)
                    .setView(view)
                    .setPositiveButton(R.string.ok) { _, _ ->
                        CredentialStore.set(subscription.name,
                                usernameEdit.text.toString().trim(),
                                passwordEdit.text.toString())
                        notifyDataSetChanged()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
        }
    }
}