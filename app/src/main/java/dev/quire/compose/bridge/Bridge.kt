package dev.quire.compose.bridge

import org.json.JSONObject

/**
 * The typed face of the bridge: one method per operation, each building the
 * request the Rust side expects.
 *
 * Typed methods rather than a public `send(json)` because the operation names
 * would otherwise be string literals at every call site, and a typo there is a
 * runtime error no compiler sees. The names match `session::Request`'s
 * `serde(rename_all = "camelCase")` spelling exactly.
 *
 * **Threading.** Nothing here is thread-safe, and nothing here should be called
 * from more than one thread at a time: the Rust side holds one session behind a
 * mutex, so calls serialize anyway, but the reply ordering a caller observes
 * would not be its own. `QuireViewModel` confines every call to one dispatcher.
 *
 * @param handle the `long` [Native.create] returned; [close] ends its life.
 */
class Bridge(private val handle: Long) {

    fun open(dataDir: String): Reply = parseReply(Native.open(handle, dataDir))

    fun boot(): Reply = send("boot")

    /** The debounced writer's tick. Call about once a second while in front. */
    fun tick(): Reply = send("tick")

    /** Write everything queued now — the app is going away. */
    fun flush(): Reply = send("flush")

    fun openPage(page: Long): Reply = send("openPage", "page" to page)

    fun createPage(parent: Long?, title: String): Reply =
        send("createPage", "parent" to parent, "title" to title)

    fun renamePage(page: Long, title: String): Reply =
        send("renamePage", "page" to page, "title" to title)

    fun deletePage(page: Long): Reply = send("deletePage", "page" to page)

    fun toggleFavorite(page: Long): Reply = send("toggleFavorite", "page" to page)

    fun toggleExpanded(page: Long): Reply = send("toggleExpanded", "page" to page)

    fun setPageLocked(page: Long, locked: Boolean): Reply =
        send("setPageLocked", "page" to page, "locked" to locked)

    /** `system` | `light` | `dark` — the same three strings the other shells store. */
    fun setTheme(theme: String): Reply = send("setTheme", "theme" to theme)

    /**
     * 收件箱's 启动时自动弹出输入框. The row is the library's (`notes.auto_input`),
     * not the device's — the desktop shell reads the same one — so this is a round
     * trip like [setTheme] rather than a local preference.
     */
    fun setAutoInput(on: Boolean): Reply = send("setAutoInput", "on" to on)

    /**
     * A keystroke. Answers [Reply.Done]: echoing a page's worth of rows back on
     * every character is the cost this rule exists to avoid.
     */
    fun setBlockText(block: Long, text: String): Reply =
        send("setBlockText", "block" to block, "text" to text)

    fun insertBlockAfter(block: Long, kind: String, text: String = ""): Reply =
        send("insertBlockAfter", "block" to block, "kind" to kind, "text" to text)

    fun appendBlock(kind: String, text: String = ""): Reply =
        send("appendBlock", "kind" to kind, "text" to text)

    fun deleteBlock(block: Long): Reply = send("deleteBlock", "block" to block)

    fun setBlockKind(block: Long, kind: String): Reply =
        send("setBlockKind", "block" to block, "kind" to kind)

    fun toggleChecked(block: Long): Reply = send("toggleChecked", "block" to block)

    fun toggleFold(block: Long): Reply = send("toggleFold", "block" to block)

    fun moveBlock(block: Long, delta: Int): Reply =
        send("moveBlock", "block" to block, "delta" to delta)

    fun moveBlockTo(block: Long, index: Int): Reply =
        send("moveBlockTo", "block" to block, "index" to index)

    fun indentList(block: Long): Reply = send("indentList", "block" to block)

    fun outdentList(block: Long): Reply = send("outdentList", "block" to block)

    // ─── shared page boards ────────────────────────────────────────────────
    //
    // Node/edge ids are the UUIDs core minted. Shapes are the short stable
    // strings (`rectangle` / `circle` / `diamond`); no width or height crosses
    // this boundary because neither core nor SQLite stores one.

    fun createBoard(page: Long): Reply = send("createBoard", "page" to page)

    fun deleteBoard(board: String): Reply = send("deleteBoard", "board" to board)

    fun boardAddNode(board: String, page: Long, shape: String): Reply =
        send("boardAddNode", "board" to board, "page" to page, "shape" to shape)

    fun boardRemoveNode(board: String, node: String): Reply =
        send("boardRemoveNode", "board" to board, "node" to node)

    fun boardMoveNode(board: String, node: String, col: Int, row: Int): Reply =
        send("boardMoveNode", "board" to board, "node" to node, "col" to col, "row" to row)

    fun boardSetShape(board: String, node: String, shape: String): Reply =
        send("boardSetShape", "board" to board, "node" to node, "shape" to shape)

    fun boardSetEdge(
        board: String,
        from: String,
        to: String,
        dashed: Boolean,
        arrow: Boolean,
    ): Reply = send(
        "boardSetEdge",
        "board" to board,
        "from" to from,
        "to" to to,
        "dashed" to dashed,
        "arrow" to arrow,
    )

    fun boardRemoveEdge(board: String, edge: String): Reply =
        send("boardRemoveEdge", "board" to board, "edge" to edge)

    // ─── SPEC §四十一: notes and tasks ──────────────────────────────────────
    //
    // Every one of these answers with the whole view, because an organizer edit
    // moves things the UI cannot predict: the row's `edited` instant (stamped on
    // the Rust side), which smart views the row belongs to now, and the counts in
    // the chips. The Kotlin side debounces the two fields a person types into, so
    // a keystroke does not pay for that.

    /**
     * A new note, from the capture overlay: its text, its tags, and — when it is a
     * reply — the note it answers, in one command.
     *
     * One command and not three because the overlay produces one thing — a note the
     * user typed — and a create-then-fill would leave a blank row on the undo stack
     * and cost three presses of 撤销 to put away.
     */
    fun orgAddNote(body: String, tags: String, ref: Long? = null): Reply =
        send("orgAddNote", "body" to body, "tags" to tags, "ref" to ref)

    /** A reply: the same command as a new note, carrying the ref it answers. */
    fun orgAddComment(parent: Long, body: String, tags: String): Reply =
        send("orgAddNote", "body" to body, "tags" to tags, "ref" to parent)

    /** An open note's text and its tags, together, for the same reason. */
    fun orgNoteContent(note: Long, body: String, tags: String): Reply =
        send("orgNoteContent", "note" to note, "body" to body, "tags" to tags)

    fun orgNoteTitle(note: Long, title: String): Reply =
        send("orgNoteTitle", "note" to note, "title" to title)

    fun orgNoteBody(note: Long, body: String): Reply =
        send("orgNoteBody", "note" to note, "body" to body)

    fun orgNotePinned(note: Long, pinned: Boolean): Reply =
        send("orgNotePinned", "note" to note, "pinned" to pinned)

    /** Comma-separated; the split is decided on the Rust side, once. */
    fun orgNoteTags(note: Long, tags: String): Reply =
        send("orgNoteTags", "note" to note, "tags" to tags)

    fun orgDeleteNote(note: Long): Reply = send("orgDeleteNote", "note" to note)

    /**
     * The capture sheet, and a board column's ＋: create with the title and the
     * tags it was given, in one step. `due` is the ISO date the field was opened
     * into when that was 今天, and null otherwise.
     */
    fun orgQuickAdd(list: Long, title: String, tags: String, due: String? = null): Reply =
        send("orgQuickAdd", "list" to list, "title" to title, "tags" to tags, "due" to due)

    fun orgTaskTitle(task: Long, title: String): Reply =
        send("orgTaskTitle", "task" to task, "title" to title)

    fun orgTaskNotes(task: Long, notes: String): Reply =
        send("orgTaskNotes", "task" to task, "notes" to notes)

    fun orgTaskDone(task: Long, done: Boolean): Reply =
        send("orgTaskDone", "task" to task, "done" to done)

    /** The priority menu's slot — the position in `Priority::ALL` (无·低·中·高). */
    fun orgTaskPriority(task: Long, slot: Int): Reply =
        send("orgTaskPriority", "task" to task, "slot" to slot)

    /** `YYYY-MM-DD`, or `""` to clear it. */
    fun orgTaskDue(task: Long, due: String): Reply =
        send("orgTaskDue", "task" to task, "due" to due)

    /** The repeat menu's slot — the position in `Repeat::ALL`. */
    fun orgTaskRepeat(task: Long, slot: Int): Reply =
        send("orgTaskRepeat", "task" to task, "slot" to slot)

    fun orgTaskTags(task: Long, tags: String): Reply =
        send("orgTaskTags", "task" to task, "tags" to tags)

    /** Move a task to another list; `-1` is the inbox. */
    fun orgTaskList(task: Long, list: Long): Reply =
        send("orgTaskList", "task" to task, "list" to list)

    fun orgDeleteTask(task: Long): Reply = send("orgDeleteTask", "task" to task)

    fun orgSubtaskAdd(task: Long): Reply = send("orgSubtaskAdd", "task" to task)

    fun orgSubtaskTitle(task: Long, subtask: Long, title: String): Reply =
        send("orgSubtaskTitle", "task" to task, "subtask" to subtask, "title" to title)

    fun orgSubtaskDone(task: Long, subtask: Long, done: Boolean): Reply =
        send("orgSubtaskDone", "task" to task, "subtask" to subtask, "done" to done)

    fun orgSubtaskDelete(task: Long, subtask: Long): Reply =
        send("orgSubtaskDelete", "task" to task, "subtask" to subtask)

    fun orgCreateList(name: String): Reply = send("orgCreateList", "name" to name)

    fun orgListName(list: Long, name: String): Reply =
        send("orgListName", "list" to list, "name" to name)

    /** The chip's colour dot, by palette slot. */
    fun orgListColor(list: Long, slot: Int): Reply =
        send("orgListColor", "list" to list, "slot" to slot)

    fun orgDeleteList(list: Long): Reply = send("orgDeleteList", "list" to list)

    /** The area's own stack — never the open page's. */
    fun orgUndo(): Reply = send("orgUndo")
    fun orgRedo(): Reply = send("orgRedo")

    // ─── 回收站 (SPEC §四十一, core ADR-0003) ────────────────────────────────
    //
    // `orgDeleteNote` / `orgDeleteTask` above now *bin* a row — the same verb the
    // 🗑 is — and these three are the rest of the bin's vocabulary: take one row
    // back out, remove one for good, or empty a whole half in one undoable batch.

    /** 恢复: take one row back out of the bin. */
    fun orgRestoreNote(note: Long): Reply = send("orgRestoreNote", "note" to note)

    fun orgRestoreTask(task: Long): Reply = send("orgRestoreTask", "task" to task)

    /** 彻底删除: the one write that removes a row. Its undo is the only way back. */
    fun orgPurgeNote(note: Long): Reply = send("orgPurgeNote", "note" to note)

    fun orgPurgeTask(task: Long): Reply = send("orgPurgeTask", "task" to task)

    /** 清空回收站 for one half, applied as **one** batch and therefore one 撤销. */
    fun orgEmptyBin(task: Boolean): Reply = send("orgEmptyBin", "task" to task)

    /**
     * 指令 (SPEC §四十一): one batch of AI instructions for the notes half (`task =
     * false`) or the tasks half. `json` is the pasted `{"operations":[…]}` payload,
     * applied by Rust **in order** and as **one** undo step; the reply's `notice`
     * carries the count of what landed and what was refused.
     */
    fun orgCommands(task: Boolean, json: String): Reply =
        send("orgCommands", "task" to task, "json" to json)

    // ─── LAN sync ───────────────────────────────────────────────────────────
    //
    // `syncState` is also the switch: the session starts the engine the first time
    // it is asked, so a shell that never opens the 同步 page spawns no threads and
    // binds no port. Everything else is that page's verbs, and every one answers
    // with the whole view — a peer table and a log line are what the screen is
    // made of, so there is no quiet path to keep.

    fun syncState(): Reply = send("syncState")

    /**
     * Start the engine, idempotently.
     *
     * Sent at launch, not only when the 同步 page is opened (ADR-0032): sync is
     * on when the app opens, so a note written on the phone reaches the desktop
     * without anyone visiting a settings page first. Quiet by design — it
     * starts threads, it changes nothing to draw.
     */
    fun syncOpen(): Reply = send("syncOpen")

    /**
     * Tell the session which transport this device is on.
     *
     * The cadence follows from it: on Wi-Fi this shell runs the desktop's
     * aggressive interval, off Wi-Fi the stored one. [kick] asks for a round
     * right away when the answer just turned to `true`, so arriving on Wi-Fi
     * does not then wait out the tail of a relaxed 60-second window.
     */
    fun syncTransport(wifi: Boolean, kick: Boolean = false): Reply =
        send("syncTransport", "wifi" to wifi, "kick" to kick)

    fun syncSetAuto(on: Boolean): Reply = send("syncSetAuto", "on" to on)

    /** Seconds, floored by the bridge at 10 — the same floor as the preset. */
    fun syncSetInterval(seconds: Long): Reply = send("syncSetInterval", "seconds" to seconds)

    fun syncSetName(name: String): Reply = send("syncSetName", "name" to name)

    /**
     * Pair with a device already heard on the wire.
     *
     * Kept for a peer still on an older build, which is the only thing that can
     * send it: with pairing gone (ADR-0029) a device on this build is admitted by
     * its announcement and never asks, so nothing in this shell's own UI calls
     * this any more. The op itself is not removed — `/sync/pair` is part of the
     * wire protocol in quire-core, and deleting one end of it would break a
     * peer's round rather than tidy anything.
     */
    fun syncPair(id: String): Reply = send("syncPair", "id" to id)

    fun syncNow(id: String): Reply = send("syncNow", "id" to id)

    /**
     * A round with every paired device, right now — the pull-to-refresh in
     * 笔记 and 任务. No argument because there is no one peer being asked
     * about, and the bridge starts the engine if this session has never opened
     * the 同步 page.
     */
    fun syncNowAll(): Reply = send("syncNowAll")

    fun syncForget(id: String): Reply = send("syncForget", "id" to id)

    /**
     * A round with the device a scanned 二维码 named.
     *
     * The by-hand door for a network that filters UDP broadcast, and not a new
     * kind of round: [id]/[name]/[address] become one row of the peer book and the
     * engine runs its ordinary pull-merge-push against it. [address] is `ip` or
     * `ip:port`, and an absent port is `quire-core`'s own.
     */
    fun syncQrPull(id: String, name: String, address: String): Reply =
        send("syncQrPull", "id" to id, "name" to name, "address" to address)

    /** Flush and free the native session. After this the handle is dead. */
    fun close() = Native.close(handle)

    private fun send(op: String, vararg fields: Pair<String, Any?>): Reply =
        parseReply(Native.dispatch(handle, request(op, fields)))

    private fun request(op: String, fields: Array<out Pair<String, Any?>>): String {
        val json = JSONObject().put("op", op)
        for ((key, value) in fields) {
            // `put(key, null)` writes a JSON null, which is what an absent
            // parent/parent-ref has to be for the Rust side's Option.
            json.put(key, value ?: JSONObject.NULL)
        }
        return json.toString()
    }
}
