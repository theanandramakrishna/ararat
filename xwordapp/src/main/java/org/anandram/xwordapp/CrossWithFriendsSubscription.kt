package org.anandram.xwordapp

import android.util.Log
import org.akop.ararat.core.Crossword
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Connection
import org.jsoup.Jsoup
import io.socket.client.Ack
import io.socket.client.IO
import io.socket.client.Socket
import org.json.JSONException
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cross With Friends (CWF) integration. "Downloading" a CWF subscription
 * uploads the newest puzzle that doesn't yet have a game and starts a shared
 * game room for it. Puzzles are uploaded anonymously (no auth header); the
 * game URL is recorded on both the [PuzzleEntry] and the [org.akop.ararat.core.CrosswordState].
 *
 * The server's `pid` column is numeric but the backend passes a UUID hex
 * string, so numeric pids are generated client-side and retried on duplicate.
 */
object CrossWithFriendsSubscription {
    const val TAG = "CrossWithFriendsSubscription"

    const val NAME = "Cross With Friends"
    const val URL = "https://crosswithfriends.com"
    const val PUZZLE_FORMAT = "cwf"

    private val UUID_MATCH = Regex("[0-9a-fA-F]{32}")
    private val GID_SLUG_MATCH = Regex("[A-Za-z0-9][A-Za-z0-9-]*")
    private val SHARE_URL_REGEX = Regex(
            "^https?://([^/?#]+)/beta/game/([^/?#]+)$")
    private val APP_URL_REGEX = Regex(
            "^lexikattam://crosswithfriends/game/([^/?#]+)$")

    const val SOCKET_URL = "https://downforacross-com.onrender.com"
    const val GAME_URL_PREFIX = "https://www.crosswithfriends.com/beta/game/"
    const val IMPORT_FORMAT = "cwfg"
    const val IMPORT_SOURCE = NAME

    private const val API = "https://crosswithfriends.com/api"
    private const val MIN_PID = 900000
    private const val MAX_PID = 999999
    private const val MAX_UPLOAD_ATTEMPTS = 5
    private const val PROBE_TIMEOUT_MS = 10_000L

    fun default(): Subscription = Subscription(
            name = NAME,
            url = URL,
            fetchFrequency = "One-Time",
            puzzleFormat = PUZZLE_FORMAT)

    fun gameUrl(gid: String): String = "https://www.crosswithfriends.com/beta/game/$gid"

    /** Our own app link for a game room; tapping it opens the app via the
     *  `lexikattam://crosswithfriends/game/<gid>` deep link. */
    fun appGameUrl(gid: String): String = "lexikattam://crosswithfriends/game/$gid"

    /**
     * Extracts the room id from a game URL (or a bare gid). Trailing slashes
     * and query strings are ignored. A dashless 32-hex UUID (e.g. a gid pasted
     * without its hyphens) is normalized to the canonical 8-4-4-4-12 form.
     */
    fun gidFromGameUrl(url: String): String? {
        val trimmed = url.trim().trimEnd('/', ' ')
        if (trimmed.isEmpty()) return null
        val gid = trimmed.substringAfterLast('/').substringBefore('?')
        if (gid.isEmpty()) return null

        val hex = UUID_MATCH.matchEntire(gid.trim())?.value ?: return gid
        val groups = intArrayOf(8, 4, 4, 4, 12)
        val normalized = StringBuilder()
        var index = 0
        for (length in groups) {
            if (index > 0) normalized.append('-')
            normalized.append(hex.substring(index, index + length).lowercase())
            index += length
        }
        return normalized.toString()
    }

    /**
     * Strict validation for the share-to-join path: the URL must be http(s),
     * must point at a Cross With Friends host, and must carry a game room
     * (`/beta/game/<gid>`). Returns the canonical room id, or null when the
     * URL isn't a CWF game link.
     */
    fun gidFromShareUrl(url: String): String? {
        val stripped = url.trim()
                .trimEnd('/')
                .substringBefore('?')
                .substringBefore('#')
        val match = SHARE_URL_REGEX.matchEntire(stripped)
        if (match == null) {
            Log.w(TAG, "CWF share: no /beta/game/<gid> match in \"$stripped\"")
            return null
        }
        val host = match.groupValues[1].lowercase()
        if (host != "crosswithfriends.com" && !host.endsWith(".crosswithfriends.com")) {
            Log.w(TAG, "CWF share: rejected host \"$host\"")
            return null
        }
        val gid = match.groupValues[2]
        if (GID_SLUG_MATCH.matchEntire(gid) == null) {
            Log.w(TAG, "CWF share: rejected gid \"$gid\" (bad slug)")
            return null
        }
        val canonical = gidFromGameUrl(gid.lowercase())
        Log.i(TAG, "CWF share: accepted $url -> $canonical")
        return canonical
    }

    /**
     * Strict validation for our own app links: the URL must use the
     * `lexikattam` scheme with the `crosswithfriends` host and carry a game
     * room (`/game/<gid>`). Returns the canonical room id, or null when the
     * URL isn't one of our app links.
     */
    fun gidFromAppUrl(url: String): String? {
        val stripped = url.trim()
                .trimEnd('/')
                .substringBefore('?')
                .substringBefore('#')
        val match = APP_URL_REGEX.matchEntire(stripped)
        if (match == null) {
            Log.w(TAG, "CWF app link: no /game/<gid> match in \"$stripped\"")
            return null
        }
        val gid = match.groupValues[1]
        if (GID_SLUG_MATCH.matchEntire(gid) == null) {
            Log.w(TAG, "CWF app link: rejected gid \"$gid\" (bad slug)")
            return null
        }
        val canonical = gidFromGameUrl(gid.lowercase())
        Log.i(TAG, "CWF app link: accepted $url -> $canonical")
        return canonical
    }

    /**
     * Fetches the puzzle behind a game room ([gid]) and adds it locally as an
     * import ("cwfg"); the entry is bound to the room so the app live-syncs
     * with it. [onImported] receives the entry (null on failure) and whether
     * the room was already joined. Callbacks fire on a background thread.
     */
    fun importGame(gid: String, url: String, onImported: (PuzzleEntry?, Boolean) -> Unit) {
        FirebaseStats.log("cwf_import_start ${gid.take(8)}")
        CwfGameImportConnection(gid, url, onImported).connect()
    }

    /**
     * Checks whether a game room still exists on the server without importing
     * anything. [onResult] is invoked at most once, on a socket thread, with:
     * - `true`  room joined successfully (present),
     * - `false` the server definitively reported the room missing,
     * - `null`  outcome unknown (connect error/timeout/unexpected error) —
     *   callers must never treat `null` as "room gone".
     */
    fun verifyGameExists(gid: String, onResult: (Boolean?) -> Unit) {
        val options = IO.Options.builder()
                .setTransports(arrayOf("websocket"))
                .setAuth(mapOf("dfacId" to "anon-${UUID.randomUUID().toString().replace("-", "").take(8)}"))
                .build()

        val s = IO.socket(SOCKET_URL, options)
        val done = AtomicBoolean(false)

        fun finish(result: Boolean?) {
            if (!done.compareAndSet(false, true)) return
            Log.i(TAG, "CWF probe gid=${gid.take(8)} -> " +
                    if (result == true) "exists" else if (result == false) "gone" else "unknown")
            s.off()
            s.disconnect()
            onResult(result)
        }

        s.on(Socket.EVENT_CONNECT) {
            Log.i(TAG, "CWF probe socket connected (gid=${gid.take(8)})")
            s.emit("join_game", gid, Ack { args ->
                val error = (args.firstOrNull() as? JSONObject)?.optString("error")
                        ?: args.firstOrNull()?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                if (error.isNullOrEmpty()) {
                    Log.i(TAG, "CWF probe join_game ok (gid=${gid.take(8)})")
                    finish(true)
                } else if (error.contains("not found", true) ||
                        error.contains("does not exist", true)) {
                    Log.w(TAG, "CWF probe room gone: $error (gid=${gid.take(8)})")
                    finish(false)
                } else {
                    Log.w(TAG, "CWF probe unexpected join error: $error (gid=${gid.take(8)})")
                    finish(null)
                }
            })
        }
        s.on(Socket.EVENT_CONNECT_ERROR) { args ->
            Log.w(TAG, "CWF probe connect error: ${args.joinToString { it.toString() }} (gid=${gid.take(8)})")
            finish(null)
        }
        s.on(Socket.EVENT_DISCONNECT) { args ->
            Log.w(TAG, "CWF probe socket disconnected: ${args.joinToString { it.toString() }} (gid=${gid.take(8)})")
            finish(null)
        }

        Thread {
            try {
                Thread.sleep(PROBE_TIMEOUT_MS)
            } catch (ignored: InterruptedException) {
            }
            Log.w(TAG, "CWF probe timeout (gid=${gid.take(8)})")
            finish(null)
        }.apply { isDaemon = true }.start()

        s.connect()
    }

    /**
     * Sweep entry point: start a CWF game for the newest puzzle that doesn't
     * have one yet. Returns 1 when a game was created, else 0.
     */
    fun download(subscription: Subscription): Int {
        return try {
            val candidate = PuzzleManager.getPuzzles().firstOrNull { it.cwfGid == null }
            if (candidate != null && createGame(candidate.id) != null) 1 else 0
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start CWF game", e)
            0
        }
    }

    /**
     * Uploads puzzle [id] to CWF and starts a game, recording the game URL on
     * the puzzle entry and its state. Returns the shareable game URL.
     */
    fun createGame(id: String): String? {
        val entry = PuzzleManager.getEntry(id)
        if (entry == null) {
            Log.w(TAG, "CWF createGame: no entry for $id")
            FirebaseStats.log("cwf_create no_entry")
            return null
        }
        val crossword = PuzzleManager.parse(
                PuzzleManager.puzzleFile(entry.id, entry.format), entry.format)
        if (crossword == null) {
            Log.w(TAG, "CWF createGame: parse failed for $id (${entry.format})")
            FirebaseStats.log("cwf_create parse_failed ${entry.format}")
            return null
        }

        val pid = uploadPuzzle(crossword)
        if (pid == null) {
            Log.w(TAG, "CWF createGame: uploadPuzzle failed")
            FirebaseStats.log("cwf_create upload_failed")
            return null
        }
        Log.i(TAG, "CWF createGame: uploaded pid=$pid")
        val gid = createGameForPid(pid)
        if (gid == null) {
            Log.w(TAG, "CWF createGame: createGameForPid failed")
            FirebaseStats.log("cwf_create game_failed")
            return null
        }
        val url = gameUrl(gid)

        PuzzleManager.setCwfGame(id, gid, url)
        Log.i(TAG, "CWF game started: $url")
        FirebaseStats.log("cwf_create ok ${gid.take(8)}")
        return url
    }

    private fun uploadPuzzle(crossword: Crossword): String? {
        val puzzle = toPuzzleJson(crossword)

        for (attempt in 0 until MAX_UPLOAD_ATTEMPTS) {
            val pid = ThreadLocalRandom.current().nextInt(MIN_PID, MAX_PID + 1).toString()
            val body = JSONObject()
                    .put("puzzle", puzzle)
                    .put("isPublic", false)
                    .put("pid", pid)

            try {
                val response = Jsoup.connect("$API/puzzle")
                        .method(Connection.Method.POST)
                        .header("Content-Type", "application/json")
                        .requestBody(body.toString())
                        .ignoreContentType(true)
                        .timeout(30_000)
                        .execute()

                if (response.statusCode() == 200) {
                    val data = JSONObject(response.body())
                    if (data.optString("pid").isNotEmpty()) {
                        Log.i(TAG, "CWF upload ok (attempt $attempt): ${data.optString("pid")}")
                        return data.optString("pid")
                    }
                } else if (response.body().contains("duplicate key")) {
                    Log.w(TAG, "CWF upload duplicate pid $pid (attempt $attempt), retrying")
                    continue
                } else {
                    Log.e(TAG, "Upload failed (${response.statusCode()}): ${response.body().take(300)}")
                    return null
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to upload puzzle (attempt $attempt)", e)
            }
        }
        Log.w(TAG, "CWF upload: exhausted $MAX_UPLOAD_ATTEMPTS attempts")
        return null
    }

    private fun createGameForPid(pid: String): String? {
        val gid = UUID.randomUUID().toString()
        val body = JSONObject()
                .put("gid", gid)
                .put("pid", pid)

        return try {
            val response = Jsoup.connect("$API/game")
                    .method(Connection.Method.POST)
                    .header("Content-Type", "application/json")
                    .requestBody(body.toString())
                    .ignoreContentType(true)
                    .timeout(30_000)
                    .execute()

            if (response.statusCode() == 200) {
                val data = JSONObject(response.body())
                val resolved = data.optString("gid", gid)
                if (resolved.isNotEmpty()) {
                    Log.i(TAG, "CWF create game ok: ${resolved.take(8)}")
                    resolved
                } else {
                    Log.w(TAG, "CWF create game returned empty gid")
                    null
                }
            } else {
                Log.e(TAG, "Create game failed (${response.statusCode()}): ${response.body().take(300)}")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create game", e)
            null
        }
    }

    /**
     * The CWF `puzzle` document for [crossword]. Notes travel in
     * `info.description` (the importer mirrors them back into `comment`),
     * answer-less puzzles are flagged with `info.noSolution`, and circled
     * cells are listed by flat index in `circles`.
     */
    internal fun toPuzzleJson(crossword: Crossword): JSONObject {
        val info = JSONObject()
                .put("title", crossword.title ?: "")
                .put("author", crossword.author ?: "")
                .put("copyright", crossword.copyright ?: "")
                .put("description", crossword.comment ?: "")
        if ((crossword.flags and Crossword.FLAG_NO_SOLUTION) != 0) {
            info.put("noSolution", true)
        }
        return JSONObject()
                .put("grid", toGridJson(crossword))
                .put("info", info)
                .put("clues", JSONObject()
                        .put("across", toCluesJson(crossword.wordsAcross))
                        .put("down", toCluesJson(crossword.wordsDown)))
                .put("circles", toCirclesJson(crossword))
                .put("shades", JSONArray())
    }

    internal fun toCirclesJson(crossword: Crossword): JSONArray {
        val circles = JSONArray()
        for (r in 0 until crossword.height) {
            for (c in 0 until crossword.width) {
                val cell = crossword.cellMap[r][c]
                if (cell != null &&
                        (cell.attrFlags.toInt() and Crossword.Cell.ATTR_CIRCLED) != 0) {
                    circles.put(r * crossword.width + c)
                }
            }
        }
        return circles
    }

    internal fun toGridJson(crossword: Crossword): JSONArray {
        val grid = JSONArray()
        for (r in 0 until crossword.height) {
            val row = JSONArray()
            for (c in 0 until crossword.width) {
                val cell = crossword.cellMap[r][c]
                row.put(when {
                    cell == null -> "."
                    !cell.isEmpty -> cell.chars[0].toString()
                    else -> ""
                })
            }
            grid.put(row)
        }
        return grid
    }

    internal fun toCluesJson(words: List<Crossword.Word>): JSONArray {
        val maxNumber = words.maxOfOrNull { it.number } ?: 0
        val clues = JSONArray()
        for (i in 0..maxNumber) clues.put("")
        for (word in words) {
            if (word.number in 0..maxNumber) {
                clues.put(word.number, word.hint ?: "")
            }
        }
        return clues
    }
}

/**
 * Maintains a Socket.io connection to a CWF game room for two-way cell sync.
 * Guests are allowed via `auth.dfacId`; [Listener] receives remote updates.
 */
class CrossWithFriendsConnection(
        private val gid: String,
        private val listener: Listener? = null) {

    interface Listener {
        /** A remote player set/cleared [value] (null = clear) at [row]/[column]. */
        fun onCellUpdated(row: Int, column: Int, value: String?)

        /** Full game history has been replayed; the board now mirrors the room. */
        fun onSyncComplete()
    }

    private val uid = "anon-${UUID.randomUUID().toString().replace("-", "").take(8)}"
    private var socket: Socket? = null

    fun connect() {
        if (socket?.connected() == true) return

        val options = IO.Options.builder()
                .setTransports(arrayOf("websocket"))
                .setAuth(mapOf("dfacId" to uid))
                .build()

        val s = IO.socket(CrossWithFriendsSubscription.SOCKET_URL, options)

        s.on(Socket.EVENT_CONNECT) {
            Log.i(CrossWithFriendsSubscription.TAG, "CWF socket connected")
            // join_game first (required for rooms/bans); its ack carries no error
            // on success, then we pull the full event history.
            s.emit("join_game", gid, Ack { args ->
                val error = (args.firstOrNull() as? JSONObject)?.optString("error")
                if (error.isNullOrEmpty()) {
                    syncAllEvents(s)
                } else {
                    Log.e(CrossWithFriendsSubscription.TAG, "CWF join_game failed: $error")
                    FirebaseStats.recordException(
                            Exception("CWF join_game failed: $error"),
                            "cwf_join", gid)
                }
            })
        }
        s.on("game_event") { args ->
            val event = args.firstOrNull() as? JSONObject ?: return@on
            if (event.optString("type") == "updateCell") {
                val params = event.optJSONObject("params") ?: return@on
                val cell = params.optJSONObject("cell") ?: return@on
                val r = cell.optInt("r", -1)
                val c = cell.optInt("c", -1)
                if (r >= 0 && c >= 0) {
                    listener?.onCellUpdated(r, c, eventValue(params))
                    Log.i(CrossWithFriendsSubscription.TAG,
                            "CWF <- cell($r,$c) = ${eventValue(params)}")
                }
            }
        }
        s.on(Socket.EVENT_DISCONNECT) { Log.i(CrossWithFriendsSubscription.TAG, "CWF socket disconnected") }
        s.on(Socket.EVENT_CONNECT_ERROR) { args ->
            Log.e(CrossWithFriendsSubscription.TAG,
                    "CWF socket error: ${args.joinToString { it.toString() }}")
            FirebaseStats.recordException(
                    Exception("CWF socket error: ${args.joinToString { it.toString() }}"),
                    "cwf_connect", gid)
        }

        socket = s
        s.connect()
    }

    private fun syncAllEvents(s: Socket) {
        s.emit("sync_all_game_events", gid, Ack { args ->
val events = args.firstOrNull() as? JSONArray
                if (events != null) {
                    applyHistory(events)
                    Log.i(CrossWithFriendsSubscription.TAG, "CWF sync: ${events.length()} events replayed")
                } else {
                Log.e(CrossWithFriendsSubscription.TAG,
                        "sync_all_game_events returned no event list")
            }
            listener?.onSyncComplete()
        })
    }

    /**
     * Reconciles the board with the room. When a solved-game snapshot was kept
     * (one create event returned with `params.game.grid`), the grid cells carry
     * the live board. Otherwise the server returns the full event history in
     * timestamp order and we replay the updateCell events.
     */
    internal fun applyHistory(events: JSONArray) {
        val list = (0 until events.length()).map { events.getJSONObject(it) }

        if (list.size == 1 && list[0].optString("type") == "create") {
            val grid = list[0].optJSONObject("params")
                    ?.optJSONObject("game")
                    ?.optJSONArray("grid")
            if (grid != null) {
                for (r in 0 until grid.length()) {
                    val row = grid.optJSONArray(r) ?: continue
                    for (c in 0 until row.length()) {
                        when (val cell = row.opt(c)) {
                            is JSONObject ->
                                listener?.onCellUpdated(r, c,
                                        cell.optString("value").ifEmpty { null })
                            is String -> listener?.onCellUpdated(r, c, cell.ifEmpty { null })
                            else -> {}
                        }
                    }
                }
                return
            }
        }

        for (event in list) {
            if (event.optString("type") != "updateCell") continue
            val params = event.optJSONObject("params") ?: continue
            val cell = params.optJSONObject("cell") ?: continue
            val r = cell.optInt("r", -1)
            val c = cell.optInt("c", -1)
            if (r >= 0 && c >= 0) {
                listener?.onCellUpdated(r, c, eventValue(params))
            }
        }
    }

    internal fun eventValue(params: JSONObject): String? =
            if (params.isNull("value")) null else params.optString("value").ifEmpty { null }

    fun disconnect() {
        socket?.disconnect()
        socket?.off()
        socket = null
    }

    val isConnected: Boolean
        get() = socket?.connected() == true

    /** Announce [value] (null = clear) at [row]/[column] to the room. */
    fun updateCell(row: Int, column: Int, value: String?) {
        socket ?: return
        if (!isConnected) return

        try {
            socket?.emit("game_event", JSONObject()
                    .put("gid", gid)
                    .put("event", buildUpdateCellEvent(row, column, value)))
            Log.i(CrossWithFriendsSubscription.TAG, "CWF -> cell($row,$column) = $value")
        } catch (e: JSONException) {
            Log.e(CrossWithFriendsSubscription.TAG, "Failed to serialize updateCell", e)
        }
    }

    /** Builds the wire payload for a board edit (null = clear). */
    internal fun buildUpdateCellEvent(row: Int, column: Int, value: String?): JSONObject =
            JSONObject()
                    .put("type", "updateCell")
                    .put("params", JSONObject()
                            .put("cell", JSONObject().put("r", row).put("c", column))
                            .put("value", value ?: JSONObject.NULL)
                            .put("autocheck", false)
                            .put("id", uid))
}

/**
 * One-shot connection used by [CrossWithFriendsSubscription.importGame]:
 * joins the room, pulls its history, stores the create event's game object
 * verbatim as a "cwfg" puzzle, and binds it to the room.
 */
class CwfGameImportConnection(
        private val gid: String,
        private val url: String,
        private val onImported: (PuzzleEntry?, Boolean) -> Unit) {

    private var socket: Socket? = null
    private var duplicate = false
    private var finished = false

    fun connect() {
        if (socket?.connected() == true) return

        val options = IO.Options.builder()
                .setTransports(arrayOf("websocket"))
                .setAuth(mapOf("dfacId" to "anon-${UUID.randomUUID().toString().replace("-", "").take(8)}"))
                .build()

        val s = IO.socket(CrossWithFriendsSubscription.SOCKET_URL, options)

        s.on(Socket.EVENT_CONNECT) {
            Log.i(CrossWithFriendsSubscription.TAG, "CWF import socket connected (gid=${gid.take(8)})")
            s.emit("join_game", gid, Ack { args ->
                Log.i(CrossWithFriendsSubscription.TAG,
                        "CWF import join_game ack: ${args.joinToString { it.toString() }}")
                val error = (args.firstOrNull() as? JSONObject)?.optString("error")
                        ?: args.firstOrNull()?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                if (error.isNullOrEmpty()) {
                    Log.i(CrossWithFriendsSubscription.TAG, "CWF import join_game ok (gid=${gid.take(8)})")
                    syncAllEvents(s)
                } else {
                    Log.e(CrossWithFriendsSubscription.TAG, "CWF import join_game failed: $error")
                    FirebaseStats.recordException(
                            Exception("CWF import join_game failed: $error"),
                            "cwf_import_join", gid)
                    complete(s, null)
                }
            })
        }
        s.on(Socket.EVENT_CONNECT_ERROR) { args ->
            Log.e(CrossWithFriendsSubscription.TAG,
                    "CWF import connect error: ${args.joinToString { it.toString() }}")
            FirebaseStats.recordException(
                    Exception("CWF import connect error: ${args.joinToString { it.toString() }}"),
                    "cwf_import_connect", gid)
            complete(s, null)
        }
        s.on(Socket.EVENT_DISCONNECT) { args ->
            Log.w(CrossWithFriendsSubscription.TAG,
                    "CWF import socket disconnected: ${args.joinToString { it.toString() }}")
            FirebaseStats.log("cwf_import_disconnect ${gid.take(8)}")
            complete(s, null)
        }

        socket = s
        Log.i(CrossWithFriendsSubscription.TAG, "CWF import connecting (gid=${gid.take(8)})")
        s.connect()
    }

    private fun syncAllEvents(s: Socket) {
        s.emit("sync_all_game_events", gid, Ack { args ->
            val events = args.firstOrNull() as? JSONArray
            if (events == null) {
                Log.w(CrossWithFriendsSubscription.TAG,
                        "CWF import sync ack: ${args.joinToString { it.toString() }}")
            }
            val game = events?.let { createEvent(it) }
                    ?.optJSONObject("params")?.optJSONObject("game")
            if (game == null) {
                Log.e(CrossWithFriendsSubscription.TAG, "CWF import: no create event found (events=${events?.length() ?: 0})")
                FirebaseStats.recordException(
                        Exception("CWF import: no create event found (events=${events?.length() ?: 0})"),
                        "cwf_import_no_create", gid)
                complete(s, null)
                return@Ack
            }

            val entry = addPuzzle(game)
            complete(s, entry)
        })
    }

    private fun createEvent(events: JSONArray): JSONObject? =
            (0 until events.length())
                    .map { events.optJSONObject(it) }
                    .firstOrNull { it?.optString("type") == "create" }

    private fun addPuzzle(game: JSONObject): PuzzleEntry? {
        val bytes = game.toString().toByteArray(Charsets.UTF_8)
        if (PuzzleManager.parse(ByteArrayInputStream(bytes), CrossWithFriendsSubscription.IMPORT_FORMAT) == null) {
            Log.e(CrossWithFriendsSubscription.TAG, "CWF import: failed to parse game JSON")
            FirebaseStats.recordException(
                    Exception("CWF import: failed to parse game JSON"),
                    "cwf_import_parse", gid)
            return null
        }

        val existing = PuzzleManager.getPuzzles().firstOrNull {
            it.cwfGid == gid || it.cwfGameUrl == url
        }
        if (existing != null) {
            duplicate = true
            return existing
        }

        val entry = PuzzleManager.addPuzzle(ByteArrayInputStream(bytes),
                format = CrossWithFriendsSubscription.IMPORT_FORMAT,
                sourceName = CrossWithFriendsSubscription.IMPORT_SOURCE)
        if (entry == null) {
            Log.e(CrossWithFriendsSubscription.TAG, "CWF import: addPuzzle returned null")
            FirebaseStats.recordException(
                    Exception("CWF import: addPuzzle returned null"),
                    "cwf_import_add", gid)
            return null
        }

        PuzzleManager.setCwfGame(entry.id, gid, url)
        Log.i(CrossWithFriendsSubscription.TAG, "CWF import added: ${entry.title} ($gid)")
        return entry
    }

    private fun complete(s: Socket, entry: PuzzleEntry?) {
        if (finished) return
        finished = true
        Log.i(CrossWithFriendsSubscription.TAG,
                "CWF import done: entry=${entry?.title ?: "null"} duplicate=$duplicate")
        socket = null
        s.disconnect()
        s.off()
        onImported(entry, duplicate)
    }
}