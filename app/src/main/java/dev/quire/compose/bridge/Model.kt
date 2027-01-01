package dev.quire.compose.bridge

import org.json.JSONArray
import org.json.JSONObject

/**
 * The wire shape, decoded.
 *
 * Hand-written from `org.json` rather than a serialization library on purpose:
 * the payloads are flat, this is the only place JSON is touched, and the
 * alternative is a compiler plugin plus a runtime for a hundred lines of
 * mapping. The one subtlety is that every position and length here is a **byte**
 * offset, because that is what `quire-core` stores for a block's inline marks —
 * [dev.quire.compose.ui.marksRange] is where they become UTF-16 spans.
 */

data class MarkRow(
    val start: Int,
    val end: Int,
    val kind: String,
    val url: String,
)

data class PageRow(
    val id: Long,
    val title: String,
    val depth: Int,
    val parent: Long?,
    val favorite: Boolean,
    val expanded: Boolean,
    val hasChildren: Boolean,
    val icon: String,
    val locked: Boolean,
) {
    /** What the row draws when the page has no icon: its title's first character. */
    val initial: String get() = title.firstOrNull()?.toString() ?: ""
}

data class BlockRow(
    val id: Long,
    val kind: String,
    val text: String,
    val checked: Boolean,
    val depth: Int,
    val parent: Long?,
    val folded: Boolean,
    val hasChildren: Boolean,
    val lang: String,
    /** Text colour slot: 0 = the theme's ink, 1..9 = gray..red. */
    val color: Int,
    /** Row background slot, same numbering; 0 = transparent. */
    val background: Int,
    val pageRef: Long?,
    val dbRef: Long?,
    val attachment: Long?,
    val imgPercent: Int,
    val marks: List<MarkRow>,
) {
    val isTextual: Boolean
        get() = kind !in setOf(
            "divider", "image", "file", "table", "table_cell", "columns", "column",
            "toc", "database", "synced", "page", "embed", "math",
        )
}

/**
 * One page-linked board node. Its UUID is the stable identity the core catalog
 * and sync merge use; [page] is the target page, resolved to [title] at export
 * time. A `null` title means that page was deleted and the node is dangling.
 */
data class BoardNodeRow(
    val id: String,
    val page: Long,
    val title: String?,
    /** `rectangle` | `circle` | `diamond`. No width/height is stored. */
    val shape: String,
    val col: Int,
    val row: Int,
)

/** One directed relationship between two board-node UUIDs. */
data class BoardEdgeRow(
    val id: String,
    val from: String,
    val to: String,
    val dashed: Boolean,
    val arrow: Boolean,
)

/**
 * The open page's board. It exists exactly when the core has a board row for
 * that page; the Kotlin canvas chooses the fixed dp sizes and draws it.
 */
data class BoardView(
    val uuid: String,
    val page: Long,
    val nodes: List<BoardNodeRow>,
    val edges: List<BoardEdgeRow>,
)

data class View(
    val pages: List<PageRow>,
    val blocks: List<BlockRow>,
    val activePage: Long?,
    val title: String,
    val icon: String,
    val locked: Boolean,
    /** The active page's core board, or null for an ordinary document page. */
    val board: BoardView?,
    val theme: String,
    /**
     * 收件箱's 启动时自动弹出输入框 — the library's `notes.auto_input` row, sent by
     * the bridge so arriving at 笔记 knows whether to open the capture overlay. The
     * desktop shell reads the same row, so the two shells cannot disagree.
     */
    val autoInput: Boolean,
    val recents: List<Long>,
    val favorites: List<Long>,
    val canUndo: Boolean,
    val canRedo: Boolean,
    /** The same two answers for the organizer's own stack. Two stacks, two pairs. */
    val orgCanUndo: Boolean,
    val orgCanRedo: Boolean,
    val notice: String?,
    val pageCount: Int,
    /**
     * SPEC §四十一's whole catalog. Rows only — the five smart views, the three
     * sorts and the row badges are derived in `ui/OrgModel.kt`, which is what
     * keeps typing in a search box off the bridge.
     */
    val org: OrgCatalog,
    /** LAN sync: this device, the peer book, the log. 同步 is its own destination. */
    val sync: SyncState,
)

// ─── the organizer's rows ───────────────────────────────────────────────────
//
// The core's own rows, not a view: `ui/OrgModel.kt` is where they become a
// screen. Every field is here because a screen draws it or a write needs it, and
// the two enums travel as the short stable strings the database stores
// (`Priority::as_str`) so no second vocabulary exists for the same fact.

data class OrgNote(
    val id: Long,
    /**
     * SPEC §四十一's 唯一 ID (core ADR-0002): what 复制 hands an AI and what a batch
     * instruction names this note by. Blank for a row an older peer sent without
     * one — [OrgModel.uid] falls back to `local:<id>` so no row is anonymous.
     */
    val uuid: String = "",
    val title: String,
    val body: String,
    val pinned: Boolean,
    val tags: List<String>,
    val created: Long,
    val edited: Long,
    /**
     * The note this one comments on, or `null`. A **dangling** id is possible and
     * is not an error: the note it named may have been deleted, and the rule is
     * that a ref which resolves to nothing simply paints as an ordinary note.
     */
    val ref: Long?,
    /**
     * The instant this note went into 回收站, or `null` while it is live (core
     * ADR-0003). The whole catalog travels — both halves of it — and which half a
     * screen draws is `OrgModel`'s question.
     */
    val deletedAt: Long? = null,
)

data class OrgSubtask(
    val id: Long,
    val title: String,
    val done: Boolean,
)

data class OrgTask(
    val id: Long,
    /** The task's 唯一 ID; see [OrgNote.uuid]. */
    val uuid: String = "",
    /** `0` is the inbox — a sentinel, not a row. */
    val list: Long,
    val title: String,
    val notes: String,
    /** `none` | `low` | `medium` | `high`. */
    val priority: String,
    /** `YYYY-MM-DD`, or null. A date, not an instant. */
    val due: String?,
    /** `none` | `daily` | `weekdays` | `weekly` | `monthly`. */
    val repeat: String,
    val done: Boolean,
    val completedAt: Long?,
    val tags: List<String>,
    val subtasks: List<OrgSubtask>,
    val created: Long,
    val edited: Long,
    /** Reading order inside the list: the "添加顺序" sort is these two numbers. */
    val ord: Long,
    /** The instant this task went into 回收站, or `null` while it is live. */
    val deletedAt: Long? = null,
)

data class OrgList(
    val id: Long,
    val name: String,
    /** Palette slot: 0 = the theme default, 1..9 = gray..red. */
    val color: Int,
    val ord: Long,
)

/** One reply's worth of the organizer. */
data class OrgCatalog(
    val notes: List<OrgNote>,
    val tasks: List<OrgTask>,
    /** The stored lists; the inbox has no row and is a chip the UI builds. */
    val lists: List<OrgList>,
) {
    companion object {
        val Empty = OrgCatalog(emptyList(), emptyList(), emptyList())
    }
}

// ─── LAN sync ───────────────────────────────────────────────────────────────
//
// The 同步 page's rows. A projection like everything else here: what the page
// draws of the peer book the session holds, never a second copy of it.

data class SyncRow(
    val id: String,
    val name: String,
    /** `android` | `windows` | `linux` | `macos` | `other`. */
    val kind: String,
    /** `ip:port`, or `""` for a device not yet heard at an address. */
    val address: String,
    val paired: Boolean,
    /** Heard within the last 15 seconds. */
    val online: Boolean,
    /** RFC 3339 of the last successful sync, or `""`. */
    val lastSync: String,
    val selfDevice: Boolean,
)

data class SyncLogRow(val at: String, val peer: String, val ok: Boolean, val message: String)

data class SyncState(
    val running: Boolean,
    /** Why this library cannot be synced, when it cannot. */
    val unsyncable: String?,
    val selfId: String,
    val selfName: String,
    val selfAddress: String,
    val auto: Boolean,
    val interval: Long,
    /**
     * What the timer is actually running at, which on Wi-Fi is not the same as
     * [interval] (ADR-0032). Drawn beside the chips, because a chip reading
     * 「30 分」 over a timer firing every 10 秒 is the page being half right.
     */
    val effectiveInterval: Long,
    /** Whether the shell has said this device is on Wi-Fi. */
    val onWifi: Boolean,
    val port: Int,
    val discoveryPort: Int,
    val busy: Boolean,
    val status: String,
    val rows: List<SyncRow>,
    val log: List<SyncLogRow>,
) {
    /**
     * Every other device this one has heard, this device excluded.
     *
     * One list, because "paired" and "merely discovered" stopped being two states
     * (ADR-0029): a row exists here because its announcement was heard, and a
     * heard device is one we sync with. The page used to split them into 已配对的
     * 设备 and 已发现的设备, which made a device the user had just opened look
     * like it was waiting for permission.
     */
    val devices: List<SyncRow> get() = rows.filter { !it.selfDevice }

    companion object {
        val Empty = SyncState(
            running = false,
            unsyncable = null,
            selfId = "",
            selfName = "",
            selfAddress = "",
            auto = true,
            interval = 60,
            effectiveInterval = 60,
            onWifi = false,
            port = 5878,
            discoveryPort = 5879,
            busy = false,
            status = "",
            rows = emptyList(),
            log = emptyList(),
        )
    }
}

/** What one call answered. */
sealed interface Reply {
    /**
     * The structure changed; redraw from this. `notice` is the line the reply has to
     * say that the view cannot — 指令's own count of what landed and what was
     * refused — and is empty for every request that has nothing to add.
     */
    data class Updated(val view: View, val notice: String = "") : Reply

    /** It stuck, and there is nothing new to draw (a keystroke, a tick, a flush). */
    data object Done : Reply

    data class Failed(val message: String) : Reply
}

internal fun parseReply(raw: String?): Reply {
    if (raw == null) {
        return Reply.Failed("桥接层不可用（native 库未加载）")
    }
    val json = try {
        JSONObject(raw)
    } catch (e: Exception) {
        return Reply.Failed("桥接层返回了无法解析的内容: ${e.message}")
    }
    if (!json.optBoolean("ok", false)) {
        return Reply.Failed(json.optString("error").ifEmpty { "未知错误" })
    }
    val view = json.optJSONObject("view") ?: return Reply.Done
    return Reply.Updated(parseView(view), json.optString("notice"))
}

private fun parseView(json: JSONObject): View = View(
    pages = json.getJSONArray("pages").mapObjects(::parsePage),
    blocks = json.getJSONArray("blocks").mapObjects(::parseBlock),
    activePage = json.longOrNull("activePage"),
    title = json.optString("title"),
    icon = json.optString("icon"),
    locked = json.optBoolean("locked"),
    board = json.optJSONObject("board")?.let(::parseBoard),
    theme = json.optString("theme", "midnight"),
    autoInput = json.optBoolean("autoInput", true),
    recents = json.getJSONArray("recents").longs(),
    favorites = json.getJSONArray("favorites").longs(),
    canUndo = json.optBoolean("canUndo"),
    canRedo = json.optBoolean("canRedo"),
    orgCanUndo = json.optBoolean("orgCanUndo"),
    orgCanRedo = json.optBoolean("orgCanRedo"),
    notice = if (json.isNull("notice")) null else json.optString("notice").ifEmpty { null },
    pageCount = json.optInt("pageCount"),
    org = json.optJSONObject("org")?.let(::parseOrg) ?: OrgCatalog.Empty,
    sync = json.optJSONObject("sync")?.let(::parseSync) ?: SyncState.Empty,
)

private fun parsePage(json: JSONObject) = PageRow(
    id = json.getLong("id"),
    title = json.optString("title"),
    depth = json.optInt("depth"),
    parent = json.longOrNull("parent"),
    favorite = json.optBoolean("favorite"),
    expanded = json.optBoolean("expanded"),
    hasChildren = json.optBoolean("hasChildren"),
    icon = json.optString("icon"),
    locked = json.optBoolean("locked"),
)

private fun parseBlock(json: JSONObject) = BlockRow(
    id = json.getLong("id"),
    kind = json.optString("kind", "paragraph"),
    text = json.optString("text"),
    checked = json.optBoolean("checked"),
    depth = json.optInt("depth"),
    parent = json.longOrNull("parent"),
    folded = json.optBoolean("folded"),
    hasChildren = json.optBoolean("hasChildren"),
    lang = json.optString("lang"),
    color = json.optInt("color"),
    background = json.optInt("background"),
    pageRef = json.longOrNull("pageRef"),
    dbRef = json.longOrNull("dbRef"),
    attachment = json.longOrNull("attachment"),
    imgPercent = json.optInt("imgPercent", 100),
    marks = json.getJSONArray("marks").mapObjects(::parseMark),
)

private fun parseBoard(json: JSONObject) = BoardView(
    uuid = json.optString("uuid"),
    page = json.optLong("page"),
    nodes = json.getJSONArray("nodes").mapObjects(::parseBoardNode),
    edges = json.getJSONArray("edges").mapObjects(::parseBoardEdge),
)

private fun parseBoardNode(json: JSONObject) = BoardNodeRow(
    id = json.optString("id"),
    page = json.optLong("page"),
    title = if (json.isNull("title")) null else json.optString("title"),
    shape = json.optString("shape", "rectangle"),
    col = json.optInt("col"),
    row = json.optInt("row"),
)

private fun parseBoardEdge(json: JSONObject) = BoardEdgeRow(
    id = json.optString("id"),
    from = json.optString("from"),
    to = json.optString("to"),
    dashed = json.optBoolean("dashed"),
    arrow = json.optBoolean("arrow", true),
)

private fun parseMark(json: JSONObject) = MarkRow(
    start = json.optInt("start"),
    end = json.optInt("end"),
    kind = json.optString("kind"),
    url = json.optString("url"),
)

private fun parseOrg(json: JSONObject) = OrgCatalog(
    notes = json.getJSONArray("notes").mapObjects(::parseNote),
    tasks = json.getJSONArray("tasks").mapObjects(::parseTask),
    lists = json.getJSONArray("lists").mapObjects(::parseList),
)

private fun parseNote(json: JSONObject) = OrgNote(
    id = json.getLong("id"),
    uuid = json.optString("uuid"),
    title = json.optString("title"),
    body = json.optString("body"),
    pinned = json.optBoolean("pinned"),
    tags = json.getJSONArray("tags").strings(),
    created = json.optLong("created"),
    edited = json.optLong("edited"),
    ref = json.longOrNull("ref"),
    deletedAt = json.longOrNull("deletedAt"),
)

private fun parseTask(json: JSONObject) = OrgTask(
    id = json.getLong("id"),
    uuid = json.optString("uuid"),
    list = json.optLong("list"),
    title = json.optString("title"),
    notes = json.optString("notes"),
    priority = json.optString("priority", "none"),
    // An absent deadline is no deadline — the empty string would be two spellings
    // of one state.
    due = if (json.isNull("due")) null else json.optString("due").ifEmpty { null },
    repeat = json.optString("repeat", "none"),
    done = json.optBoolean("done"),
    completedAt = json.longOrNull("completedAt"),
    tags = json.getJSONArray("tags").strings(),
    subtasks = json.getJSONArray("subtasks").mapObjects(::parseSubtask),
    created = json.optLong("created"),
    edited = json.optLong("edited"),
    ord = json.optLong("ord"),
    deletedAt = json.longOrNull("deletedAt"),
)

private fun parseSubtask(json: JSONObject) = OrgSubtask(
    id = json.getLong("id"),
    title = json.optString("title"),
    done = json.optBoolean("done"),
)

private fun parseList(json: JSONObject) = OrgList(
    id = json.getLong("id"),
    name = json.optString("name"),
    color = json.optInt("color"),
    ord = json.optLong("ord"),
)

private fun parseSync(json: JSONObject) = SyncState(
    running = json.optBoolean("running"),
    unsyncable = if (json.isNull("unsyncable")) null else json.optString("unsyncable").ifEmpty { null },
    selfId = json.optString("selfId"),
    selfName = json.optString("selfName"),
    selfAddress = json.optString("selfAddress"),
    auto = json.optBoolean("auto", true),
    interval = json.optLong("interval", 60),
    // No field on the wire (a build before ADR-0032) means no Wi-Fi known, so
    // the effective cadence is the stored one rather than an invented 10 秒.
    effectiveInterval = json.optLong("effectiveInterval", json.optLong("interval", 60)),
    onWifi = json.optBoolean("onWifi"),
    port = json.optInt("port", 5878),
    discoveryPort = json.optInt("discoveryPort", 5879),
    busy = json.optBoolean("busy"),
    status = json.optString("status"),
    rows = json.getJSONArray("rows").mapObjects(::parseSyncRow),
    log = json.getJSONArray("log").mapObjects(::parseSyncLog),
)

private fun parseSyncRow(json: JSONObject) = SyncRow(
    id = json.optString("id"),
    name = json.optString("name"),
    kind = json.optString("kind"),
    address = json.optString("address"),
    paired = json.optBoolean("paired"),
    online = json.optBoolean("online"),
    lastSync = json.optString("lastSync"),
    selfDevice = json.optBoolean("selfDevice"),
)

private fun parseSyncLog(json: JSONObject) = SyncLogRow(
    at = json.optString("at"),
    peer = json.optString("peer"),
    ok = json.optBoolean("ok"),
    message = json.optString("message"),
)

private fun JSONObject.longOrNull(name: String): Long? =
    if (isNull(name)) null else getLong(name)

private fun <T> JSONArray.mapObjects(parse: (JSONObject) -> T): List<T> =
    (0 until length()).map { parse(getJSONObject(it)) }

private fun JSONArray.longs(): List<Long> = (0 until length()).map { getLong(it) }

private fun JSONArray.strings(): List<String> = (0 until length()).map { optString(it) }
