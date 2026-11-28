package org.anandram.xwordapp

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.google.android.material.navigation.NavigationView
import com.google.android.material.tabs.TabLayout

import java.io.ByteArrayInputStream
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PuzzleListActivity : AppCompatActivity() {

    companion object {
        private const val RC_PICK_PUZZLE = 9002
        private const val TAG = "PuzzleListActivity"

        private const val TAB_ALL = 0
        private const val TAB_UNSOLVED = 1
        private const val TAB_SOLVED = 2
        private const val TAB_BY_SOURCE = 3

        @Volatile private var liveGameProbeDone = false

        @Volatile private var startupSweepDone = false

        private val URL_REGEX = Regex("https?://\\S+")
        private val APP_URL_REGEX = Regex("lexikattam://\\S+")
    }

    private lateinit var listView: ListView
    private lateinit var tabLayout: TabLayout
    private lateinit var toolbar: Toolbar
    private lateinit var drawerLayout: DrawerLayout
    private lateinit var puzzleAdapter: PuzzleListAdapter
    private lateinit var subscriptionAdapter: ArrayAdapter<Subscription>
    private lateinit var driveManager: DriveManager

    private var currentSource: String? = null

    private var selectionMode = false
    private val selectedIds = LinkedHashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_puzzle_list)
        applySystemBarInsets()

        PuzzleManager.init(this)
        SubscriptionManager.init(this)
        title = getString(R.string.app_name)

        driveManager = DriveManager(this)
        driveManager.setupSignIn()

        listView = findViewById(R.id.puzzle_list)
        tabLayout = findViewById(R.id.tabs)
        toolbar = findViewById(R.id.toolbar)
        drawerLayout = findViewById(R.id.drawer_layout)
        val navigationView = findViewById<NavigationView>(R.id.nav_view)

        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener {
            if (selectionMode) {
                exitSelectionMode()
            } else if (currentSource == null) {
                drawerLayout.openDrawer(GravityCompat.START)
            } else {
                currentSource = null
                renderBySource()
                updateActionBar()
            }
        }
        navigationView.setNavigationItemSelectedListener { item ->
            drawerLayout.closeDrawer(GravityCompat.START)
            when (item.itemId) {
                R.id.menu_add_puzzle -> pickPuzzleFile()
                R.id.menu_join_cwf -> showJoinGameDialog()
                R.id.menu_subscriptions ->
                    startActivity(Intent(this, SubscriptionsActivity::class.java))
                R.id.menu_sign_in_drive -> driveManager.signIn()
                R.id.menu_settings -> startActivity(Intent(this, SettingsActivity::class.java))
            }
            true
        }
        if (!BuildConfig.DEBUG) {
            navigationView.menu.findItem(R.id.menu_sign_in_drive).isVisible = false
        }

        puzzleAdapter = PuzzleListAdapter(this, mutableListOf(), selectedIds)
        subscriptionAdapter = SubscriptionAdapter(this, mutableListOf())

        listView.setOnItemClickListener { _, _, position, _ ->
            if (listView.adapter === subscriptionAdapter) {
                val subscription = subscriptionAdapter.getItem(position)
                        ?: return@setOnItemClickListener
                currentSource = subscription.name
                renderBySource()
                updateActionBar()
            } else {
                val entry = puzzleAdapter.getItem(position) ?: return@setOnItemClickListener
                if (selectionMode) {
                    toggleSelected(entry.id)
                } else {
                    val intent = Intent(this, MainActivity::class.java)
                            .putExtra(MainActivity.EXTRA_PUZZLE_ID, entry.id)
                    startActivity(intent)
                }
            }
        }

        listView.setOnItemLongClickListener { _, _, position, _ ->
            if (listView.adapter === subscriptionAdapter) return@setOnItemLongClickListener false
            val entry = puzzleAdapter.getItem(position) ?: return@setOnItemLongClickListener false
            if (!selectionMode) enterSelectionMode()
            selectedIds.add(entry.id)
            onSelectionChanged()
            true
        }

        listOf(R.string.tab_all, R.string.tab_unsolved, R.string.tab_solved,
                R.string.tab_by_source).forEach {
            tabLayout.addTab(tabLayout.newTab().setText(it))
        }
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (selectionMode) exitSelectionMode()
                renderTab(tab.position)
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {
                if (tab.position == TAB_BY_SOURCE) {
                    if (selectionMode) exitSelectionMode()
                    currentSource = null
                    renderTab(tab.position)
                    updateActionBar()
                }
            }
        })
        // Select the tab as well as rendering it, so the tab strip and the
        // list agree. Selecting fires onTabSelected -> renderTab(TAB_UNSOLVED).
        tabLayout.getTabAt(TAB_UNSOLVED)?.select() ?: renderTab(TAB_UNSOLVED)
        updateActionBar()
        updateSessionKeys()
        handleShareIntent(intent)
        startupSweep()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val uri = intent.data?.toString() ?: return
            Log.i(TAG, "App link received: $uri")
            FirebaseStats.log("app_link_received")
            val gid = CrossWithFriendsSubscription.gidFromAppUrl(uri)
            if (gid != null) {
                FirebaseStats.logEvent(FirebaseStats.EVENT_JOIN_GAME_SHARE_RECEIVED,
                        mapOf("gid" to gid.take(8), "via" to "app_link"))
                importCwfGame(gid, navigateOnJoin = true)
            } else {
                Log.w(TAG, "App link rejected: $uri")
                Toast.makeText(this, R.string.cwf_cannot_join, Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.getStringExtra(Intent.EXTRA_TITLE) ?: return
        Log.i(TAG, "Share received: $text")
        FirebaseStats.log("share_received")
        joinGameFromShare(text)
    }

    private fun joinGameFromShare(text: String) {
        var found = false
        for (urlMatch in URL_REGEX.findAll(text)) {
            val url = urlMatch.value.trimEnd(')', '.', ',', '>')
            val gid = CrossWithFriendsSubscription.gidFromShareUrl(url)
            if (gid != null) {
                found = true
                Log.i(TAG, "Share url=$url -> gid=$gid")
                FirebaseStats.logEvent(FirebaseStats.EVENT_JOIN_GAME_SHARE_RECEIVED,
                        mapOf("gid" to gid.take(8)))
                importCwfGame(gid, navigateOnJoin = true)
                return
            }
            Log.w(TAG, "Share url rejected: $url")
        }
        for (urlMatch in APP_URL_REGEX.findAll(text)) {
            val url = urlMatch.value.trimEnd(')', '.', ',', '>')
            val gid = CrossWithFriendsSubscription.gidFromAppUrl(url)
            if (gid != null) {
                found = true
                Log.i(TAG, "Share app link=$url -> gid=$gid")
                FirebaseStats.logEvent(FirebaseStats.EVENT_JOIN_GAME_SHARE_RECEIVED,
                        mapOf("gid" to gid.take(8)))
                importCwfGame(gid, navigateOnJoin = true)
                return
            }
            Log.w(TAG, "Share app link rejected: $url")
        }
        if (!found) {
            Toast.makeText(this, R.string.cwf_cannot_join, Toast.LENGTH_SHORT).show()
        }
        FirebaseStats.log("share_received has_cwf_url=$found")
        FirebaseStats.logEvent(FirebaseStats.EVENT_JOIN_GAME_SHARE_RECEIVED,
                mapOf("has_cwf_url" to found))
    }

    /** Keeps Crashlytics session keys current for the puzzle library. */
    private fun updateSessionKeys() {
        val puzzles = PuzzleManager.getPuzzles()
        FirebaseStats.setCustomKey("num_puzzles", puzzles.size.toLong())
        FirebaseStats.setCustomKey("cwf_games_joined",
                puzzles.count { it.cwfGid != null }.toLong())
    }

    override fun onResume() {
        super.onResume()
        updateSessionKeys()
        refreshList()
        probeLiveGames()
    }

    /**
     * Once per process, downloads due puzzles for every enabled subscription
     * on a background thread — the same sweep as the manual download screen,
     * honoring skip dates, credentials, and kill switches. The list refreshes
     * silently if anything arrived.
     */
    private fun startupSweep() {
        if (startupSweepDone) return
        startupSweepDone = true
        Thread {
            try {
                CredentialStore.init(this)
                val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                val enabled = SubscriptionManager.getSubscriptions().filter { it.enabled }
                if (enabled.isNotEmpty()) {
                    FirebaseStats.log("startup_sweep_start count=${enabled.size}")
                    var addedTotal = 0
                    for (subscription in enabled) {
                        if (subscription.isSkipped(today)) continue
                        if (!subscription.isDownloadable(CredentialStore.has(subscription.name))) continue
                        // Stamp only after the sweep returns: a One-Time source
                        // that is interrupted mid-backfill stays due next launch.
                        addedTotal += SubscriptionSweep.downloadFromSubscription(subscription)
                        SubscriptionManager.markDownloadStarted(subscription.name, today)
                    }
                    FirebaseStats.log("startup_sweep_done added=$addedTotal")
                    if (addedTotal > 0) {
                        runOnUiThread {
                            updateSessionKeys()
                            refreshList()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Startup sweep failed", e)
            } finally {
                // Back up after the sweep so anything it just downloaded is in
                // the zip. No subscriptions is not a reason to skip the backup.
                backupToDriveIfSignedIn()
            }
        }.start()
    }

    /** One automatic backup per process for an already signed-in account. */
    internal fun backupToDriveIfSignedIn() {
        if (!driveManager.isSignedIn) return
        FirebaseStats.log("startup_drive_backup")
        driveManager.saveToDrive { message ->
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    /** Once per session, verifies every joined CWF room still exists. Rooms the
     *  server reports as gone are unbound from their puzzle (the entry stops
     *  showing "Live game in progress"). Outcomes that are merely unknown
     *  (connect error/timeout) leave the binding untouched. */
    private fun probeLiveGames() {
        if (liveGameProbeDone) return
        liveGameProbeDone = true
        val live = PuzzleManager.getPuzzles().filter { it.cwfGid != null }
        Log.i(TAG, "probing ${live.size} live CWF game(s)")
        for (entry in live) {
            val gid = entry.cwfGid ?: continue
            CrossWithFriendsSubscription.verifyGameExists(gid) { exists ->
                if (exists == false) {
                    Log.w(TAG, "CWF game room gone for ${entry.title} (${gid.take(8)}); clearing binding")
                    FirebaseStats.log("cwf_probe_gone ${gid.take(8)}")
                    runOnUiThread {
                        PuzzleManager.setCwfGame(entry.id, null, null)
                        refreshList()
                    }
                }
            }
        }
    }

    private fun refreshList() {
        val position = tabLayout.selectedTabPosition
        renderTab(if (position >= 0) position else TAB_UNSOLVED)
    }

    private fun renderTab(position: Int) {
        when (position) {
            TAB_ALL -> showPuzzles(PuzzleManager.getPuzzles())
            TAB_UNSOLVED -> showPuzzles(
                    PuzzleManager.getPuzzles().filter { PuzzleManager.solvedPercent(it.id) < 100 })
            TAB_SOLVED -> showPuzzles(
                    PuzzleManager.getPuzzles().filter { PuzzleManager.solvedPercent(it.id) >= 100 })
            else -> renderBySource()
        }
    }

    private fun renderBySource() {
        val source = currentSource
        if (source == null) {
            val puzzles = PuzzleManager.getPuzzles()
            val puzzlesBySource = puzzles.groupBy { it.source }.keys
            subscriptionAdapter.clear()
            if (puzzles.any { it.source == null }) {
                subscriptionAdapter.add(
                        Subscription(name = getString(R.string.manually_added)))
            }
            subscriptionAdapter.addAll(SubscriptionManager.getSubscriptions()
                    .filter { it.name in puzzlesBySource })
            listView.adapter = subscriptionAdapter
        } else if (source == getString(R.string.manually_added)) {
            showPuzzles(PuzzleManager.getPuzzles().filter { it.source == null })
        } else {
            showPuzzles(PuzzleManager.getPuzzles().filter { it.source == source })
        }
    }

    private fun showPuzzles(puzzles: List<PuzzleEntry>) {
        puzzleAdapter.clear()
        puzzleAdapter.addAll(puzzles)
        listView.adapter = puzzleAdapter
    }

    private fun updateActionBar() {
        if (selectionMode) {
            toolbar.setNavigationIcon(R.drawable.ic_arrow_back)
            drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
            title = getString(R.string.selected_count, selectedIds.size)
            return
        }
        val source = currentSource
        if (source == null) {
            toolbar.setNavigationIcon(R.drawable.ic_menu)
            drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED)
        } else {
            toolbar.setNavigationIcon(R.drawable.ic_arrow_back)
            drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        }
        title = source ?: getString(R.string.app_name)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.activity_puzzle_list, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.menu_delete)?.isVisible = selectionMode
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.menu_delete) {
            confirmDeleteSelected()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onBackPressed() {
        if (selectionMode) {
            exitSelectionMode()
        } else {
            super.onBackPressed()
        }
    }

    private fun enterSelectionMode() {
        selectionMode = true
        drawerLayout.closeDrawer(GravityCompat.START)
        updateActionBar()
        invalidateOptionsMenu()
    }

    private fun exitSelectionMode() {
        selectionMode = false
        selectedIds.clear()
        updateActionBar()
        invalidateOptionsMenu()
        puzzleAdapter.notifyDataSetChanged()
    }

    private fun toggleSelected(id: String) {
        if (!selectedIds.add(id)) selectedIds.remove(id)
        onSelectionChanged()
    }

    /** Refreshes highlight + count; dropping the last selection exits the mode. */
    private fun onSelectionChanged() {
        if (selectedIds.isEmpty()) {
            exitSelectionMode()
            return
        }
        updateActionBar()
        puzzleAdapter.notifyDataSetChanged()
    }

    private fun confirmDeleteSelected() {
        AlertDialog.Builder(this)
                .setMessage(getString(R.string.delete_puzzles_confirm, selectedIds.size))
                .setPositiveButton(R.string.ok) { _, _ -> deleteSelected() }
                .setNegativeButton(R.string.cancel, null)
                .show()
    }

    private fun deleteSelected() {
        val ids = selectedIds.toList()
        for (id in ids) {
            PuzzleManager.deletePuzzle(id)
        }
        Log.i(TAG, "deleted ${ids.size} puzzle(s)")
        FirebaseStats.log("puzzles_deleted count=${ids.size}")
        exitSelectionMode()
        updateSessionKeys()
        refreshList()
    }

    private fun pickPuzzleFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, RC_PICK_PUZZLE)
    }

    /**
     * Asks for a Cross With Friends game URL (pre-filled with the game
     * prefix), then imports the puzzle behind that room.
     */
    private fun showJoinGameDialog() {
        val input = EditText(this)
        val padding = (16 * resources.displayMetrics.density).toInt()
        input.setPadding(padding, padding, padding, padding)
        input.setText(CrossWithFriendsSubscription.GAME_URL_PREFIX)

        AlertDialog.Builder(this)
                .setTitle(R.string.game_url)
                .setView(input)
                .setPositiveButton(R.string.ok) { _, _ ->
                    val url = input.text?.toString()?.trim().orEmpty()
                    val gid = CrossWithFriendsSubscription.gidFromGameUrl(url)
                    if (gid == null) {
                        Toast.makeText(this, R.string.cwf_invalid_game_url,
                                Toast.LENGTH_SHORT).show()
                    } else {
                        importCwfGame(gid)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
    }

    private fun importCwfGame(gid: String, navigateOnJoin: Boolean = false) {
        Log.i(TAG, "cwf import start gid=${gid.take(8)} navigate=$navigateOnJoin")
        Toast.makeText(this, R.string.cwf_import_started, Toast.LENGTH_SHORT).show()
        FirebaseStats.logEvent(FirebaseStats.EVENT_JOIN_GAME_START,
                mapOf("gid" to gid.take(8), "from_share" to navigateOnJoin))

        val url = CrossWithFriendsSubscription.gameUrl(gid)
        CrossWithFriendsSubscription.importGame(gid, url) { entry, duplicate ->
            val outcome = when {
                entry == null -> "failed"
                duplicate -> "duplicate"
                else -> "succeeded"
            }
            Log.i(TAG, "cwf import done gid=${gid.take(8)} outcome=$outcome")
            FirebaseStats.log("cwf_import_done ${gid.take(8)} $outcome")
            FirebaseStats.logEvent(
                    when {
                        entry == null -> FirebaseStats.EVENT_JOIN_GAME_FAILED
                        duplicate -> FirebaseStats.EVENT_JOIN_GAME_DUPLICATE
                        else -> FirebaseStats.EVENT_JOIN_GAME_SUCCEEDED
                    },
                    mapOf("gid" to gid.take(8), "from_share" to navigateOnJoin))
            runOnUiThread {
                val toastRes = when {
                    entry == null ->
                        if (navigateOnJoin) R.string.cwf_cannot_join
                        else R.string.cwf_import_failed
                    duplicate -> R.string.cwf_import_duplicate
                    else -> R.string.cwf_imported
                }
                Log.i(TAG, "cwf import toast res=$toastRes")
                Toast.makeText(this, toastRes, Toast.LENGTH_SHORT).show()
                if (entry != null && navigateOnJoin) {
                    startActivity(Intent(this, MainActivity::class.java)
                            .putExtra(MainActivity.EXTRA_PUZZLE_ID, entry.id))
                } else {
                    refreshList()
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        when (requestCode) {
            RC_PICK_PUZZLE -> {
                if (resultCode == Activity.RESULT_OK) {
                    data?.data?.let { uri ->
                        val fileName = displayName(uri)
                        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        val format = bytes?.let { PuzzleManager.detectFormat(fileName, it) } ?: "puz"
                        val added = bytes?.let {
                            PuzzleManager.addPuzzle(ByteArrayInputStream(it),
                                    format = format, downloadUrl = "file:$fileName")
                        }
                        if (added == null) {
                            Toast.makeText(this, R.string.add_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                    refreshList()
                }
            }
            DriveManager.RC_SIGN_IN -> driveManager.handleSignInResult(requestCode, data)
        }
    }

    private fun displayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else ""
                } else {
                    ""
                }
            } ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    private class SubscriptionAdapter(
            context: Context,
            objects: List<Subscription>) : ArrayAdapter<Subscription>(context, 0, objects) {

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(context)
                    .inflate(android.R.layout.simple_list_item_1, parent, false)
            val textView = view.findViewById<TextView>(android.R.id.text1)
            textView.text = getItem(position)?.name
            return view
        }
    }

    private class PuzzleListAdapter(
            context: Context,
            objects: List<PuzzleEntry>,
            private val selectedIds: Set<String>) : ArrayAdapter<PuzzleEntry>(context, 0, objects) {

        private val dateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM)

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(context)
                    .inflate(R.layout.item_puzzle, parent, false)

            val entry = getItem(position) ?: return view
            view.isActivated = selectedIds.contains(entry.id)
            view.findViewById<TextView>(R.id.puzzle_title).text = entry.title
            view.findViewById<TextView>(R.id.puzzle_author).text = entry.author

            val modified = entry.modified.takeIf { it > 0 }
                    ?: PuzzleManager.puzzleFile(entry.id, entry.format).lastModified()
            val modifiedText = view.findViewById<TextView>(R.id.puzzle_modified)
            modifiedText.text = if (modified > 0) {
                dateFormat.format(Date(modified))
            } else {
                ""
            }

            val progressText = view.findViewById<TextView>(R.id.puzzle_progress)
            val percent = PuzzleManager.solvedPercent(entry.id)
            progressText.text = if (percent > 0) {
                context.getString(R.string.solved_percent, percent)
            } else {
                ""
            }

            view.findViewById<TextView>(R.id.puzzle_time).text =
                    PuzzleManager.formatTime(PuzzleManager.getTimeSpent(entry.id))

            view.findViewById<TextView>(R.id.puzzle_live).visibility =
                    if (entry.cwfGid != null) View.VISIBLE else View.INVISIBLE

            return view
        }
    }
}