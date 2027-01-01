package dev.quire.compose

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.quire.compose.bridge.Bridge
import dev.quire.compose.bridge.Native
import dev.quire.compose.bridge.Network
import dev.quire.compose.bridge.OrgCatalog
import dev.quire.compose.bridge.Reply
import dev.quire.compose.bridge.View
import dev.quire.compose.ui.MarkdownText
import dev.quire.compose.ui.ORG_TAB_NOTES
import dev.quire.compose.ui.ORG_TAB_TASKS
import dev.quire.compose.ui.OrgModel
import dev.quire.compose.ui.PageTree
import dev.quire.compose.ui.StagedReceipt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The shell's one state holder: the last view the bridge sent, and every
 * operation the UI can ask for.
 *
 * **One call at a time.** The native session is a single workspace behind a
 * mutex, so a second caller would not corrupt it — it would just observe
 * replies in an order it did not choose, and the UI would settle on whichever
 * landed last. Every call therefore goes through one single-threaded dispatcher:
 * the ordering the UI sees is the ordering it asked for.
 *
 * **One writer.** The Rust side owns the debounced queue; this class owns the
 * clock that drains it (a tick a second while the app is in front, a flush when
 * it goes away, a final flush on close). Android gives an app no reliable
 * "about to die" callback, so the honest design is "write early and often".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QuireViewModel(application: Application) : AndroidViewModel(application) {

    private val bridge = Bridge(Native.create())
    private val bridgeDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    /** The last full view, or null until the library has opened. */
    var view by mutableStateOf<View?>(null)
        private set

    /**
     * The board page is open on this device but the reader asked for its
     * document half (the blocks still exist; board data is an extra row, not a
     * replacement for the page's blocks). Local-only view state: the board
     * itself and every node/edge are in core and travel by sync.
     */
    var boardShowDocument by mutableStateOf(false)
        private set

    /** The last failure, shown as a bar; cleared by the next successful call. */
    var error by mutableStateOf<String?>(null)
        private set

    /** The line the notice bar shows — a recovered backup, or 指令's own count. */
    var notice by mutableStateOf<String?>(null)
        private set

    /**
     * The last line the bar adopted, so a reply repeating it does not re-show it.
     * The Rust side holds the notice until something replaces it and clones it
     * into every reply, so without this a dismissed startup notice would come back
     * on the next keystroke.
     */
    private var lastNotice: String? = null

    /**
     * The block a reply just created, waiting for the caret.
     *
     * The new row's id is not knowable before its reply — the core allocates it —
     * so the UI cannot ask for it, it has to be told. The id is found by
     * difference (what is in the new page that was not in the old one), which is
     * exact rather than the usual "the highest id, probably" guess.
     */
    var pendingFocus by mutableStateOf<Long?>(null)
        private set

    fun consumeFocus() {
        pendingFocus = null
    }

    private var foreground = false
    private var closed = false

    /**
     * The library answered `open`. Before it, a sync call would be answered
     * 「the library is not open」 and land as an error bar — so the
     * return-to-foreground catch-up waits for this, the same gate the network
     * observer sits behind.
     */
    private var opened = false

    /**
     * The transport last reported to the session, so a callback that repeats the
     * current one is not sent again.
     *
     * `ConnectivityManager` fires `onAvailable` more than once for one physical
     * change, and a `syncTransport` per callback would put a bridge call on every
     * network flap — a round's worth of nothing, several times a minute. Also
     * `null` before the launch sets it, so the first callback is a real change
     * and is sent even if it agrees with what launch already said.
     */
    private var lastWifi: Boolean? = null

    /** Undoes [Network.observe]. `null` until it is registered. */
    private var stopWatchingNetwork: (() -> Unit)? = null

    init {
        viewModelScope.launch {
            // `internalDataPath` on the Rust side was `<files>/Quire`, the same
            // folder name a desktop install makes, so a library can be carried
            // between the two shells without the store noticing which it is on.
            val dataDir = File(getApplication<Application>().filesDir, "Quire").absolutePath
            apply(withContext(bridgeDispatcher) { bridge.open(dataDir) })
            opened = true
            // The library is open, so the session can answer a sync round.
            // Starting it here rather than on a visit to 同步 is the whole of
            // 「进入界面就打开同步」(ADR-0032).
            syncStart()
            // Registered only now, and not in `init` beside it: a dispatch sent
            // before `open` lands is answered with 「the library is not open」,
            // which would surface as an error banner the user cannot act on.
            // `ConnectivityManager` fires its first `onAvailable` within
            // milliseconds of registration, so the initial transport still comes
            // out of here — as the `lastWifi` guard below turns the duplicate
            // into no second bridge call.
            val app = getApplication<Application>()
            lastWifi = Network.isOnWifi(app)
            stopWatchingNetwork = Network.observe(app) { wifi ->
                if (wifi == lastWifi) return@observe
                lastWifi = wifi
                syncStart(kick = wifi)
            }
        }
        // The writer's clock. Ticking while backgrounded would keep a wakeup
        // every second for a queue that is already empty, so the loop runs but
        // the work does not. The reply is not dropped: the tick is also LAN
        // sync's heartbeat, and a round that finished under it answers with the
        // whole view — applying it here is what makes a peer's edits appear on
        // their own, without a pull or a page visit to fetch them.
        viewModelScope.launch {
            while (true) {
                delay(if (foreground) TICK_MS else BACKGROUND_SYNC_TICK_MS)
                // The HTTP server queues snapshot work for this session. Keep
                // draining that queue at a low rate while backgrounded, or a
                // peer's request sits unanswered until this app is reopened.
                val reply = withContext(bridgeDispatcher) { bridge.tick() }
                if (foreground) (reply as? Reply.Updated)?.let(::apply)
            }
        }
    }

    /** The app came to the front (tick, plus a sync catch-up) or went away (write now). */
    fun setForeground(front: Boolean) {
        if (front == foreground) return
        foreground = front
        if (front) {
            // Back in front after being away: whatever a peer pushed while the
            // phone was asleep is a round away, not a window away. Idempotent,
            // and gated on `opened` because `onStart` can beat the library.
            if (opened) syncStart(kick = true)
        } else {
            flush()
        }
    }

    fun dismissNotice() {
        notice = null
    }

    fun dismissError() {
        error = null
    }

    // ─── pages ──────────────────────────────────────────────────────────────

    fun openPage(page: Long) = act { bridge.openPage(page) }

    fun createPage(parent: Long?, title: String = "") = act { bridge.createPage(parent, title) }

    fun renamePage(page: Long, title: String) = act { bridge.renamePage(page, title) }

    fun toggleFavorite(page: Long) = act { bridge.toggleFavorite(page) }

    fun toggleExpanded(page: Long) = act { bridge.toggleExpanded(page) }

    fun setPageLocked(page: Long, locked: Boolean) = act { bridge.setPageLocked(page, locked) }

    fun setTheme(theme: String) = act { bridge.setTheme(theme) }

    /** 收件箱's 启动时自动弹出输入框 — the library's row, written through the bridge. */
    fun setAutoInput(on: Boolean) = act { bridge.setAutoInput(on) }

    /**
     * 收件箱's 启动时自动弹出输入框, the library's own row: on unless it has been
     * turned off. Read off the last reply rather than mirrored into a field, because
     * the view is the one place the value lives — the same rule `theme` keeps.
     */
    val autoInputOnStart: Boolean get() = view?.autoInput != false

    // ─── blocks ─────────────────────────────────────────────────────────────

    /** A keystroke. Deliberately `Reply.Done`: nothing comes back to redraw. */
    fun setBlockText(block: Long, text: String) = act { bridge.setBlockText(block, text) }

    fun insertBlockAfter(block: Long, kind: String = KIND_PARAGRAPH, text: String = "") =
        actCreatingBlock { bridge.insertBlockAfter(block, kind, text) }

    fun appendBlock(kind: String = KIND_PARAGRAPH, text: String = "") =
        actCreatingBlock { bridge.appendBlock(kind, text) }

    fun deleteBlock(block: Long) = act { bridge.deleteBlock(block) }

    fun setBlockKind(block: Long, kind: String) = act { bridge.setBlockKind(block, kind) }

    fun toggleChecked(block: Long) = act { bridge.toggleChecked(block) }

    fun toggleFold(block: Long) = act { bridge.toggleFold(block) }

    fun moveBlock(block: Long, delta: Int) = act { bridge.moveBlock(block, delta) }

    fun indentList(block: Long) = act { bridge.indentList(block) }

    fun outdentList(block: Long) = act { bridge.outdentList(block) }

    // ─── shared page boards ────────────────────────────────────────────────

    fun createBoard(page: Long) = act { bridge.createBoard(page) }

    fun deleteBoard(board: String) = act { bridge.deleteBoard(board) }

    fun boardAddNode(board: String, page: Long, shape: String = "rectangle") =
        act { bridge.boardAddNode(board, page, shape) }

    fun boardRemoveNode(board: String, node: String) = act { bridge.boardRemoveNode(board, node) }

    fun boardMoveNode(board: String, node: String, col: Int, row: Int) =
        act { bridge.boardMoveNode(board, node, col, row) }

    fun boardSetShape(board: String, node: String, shape: String) =
        act { bridge.boardSetShape(board, node, shape) }

    fun boardSetEdge(
        board: String,
        from: String,
        to: String,
        dashed: Boolean,
        arrow: Boolean,
    ) = act { bridge.boardSetEdge(board, from, to, dashed, arrow) }

    fun boardRemoveEdge(board: String, edge: String) =
        act { bridge.boardRemoveEdge(board, edge) }

    /** Show the board of the open page again (the default when it has one). */
    fun showBoard() {
        boardShowDocument = false
    }

    /** Show the document body of a board page on this device only. */
    fun showBoardDocument() {
        boardShowDocument = true
    }

    // ─── links ──────────────────────────────────────────────────────────────
    //
    // The shell's half of the desktop's `open_link` (ADR-0023). An address the
    // document carries is opened by the *system*, never by this app — there is no
    // HTML here either (ADR-0023 records the decision): the app stores no HTML and
    // draws none, so a URL is the browser's or the mail app's to render.

    /**
     * Open [url] outside the app. A `quire://page/<id>` address is the document's
     * own navigation and is followed in-app; anything else is handed to an
     * `ACTION_VIEW` Intent, but only after [withScheme] gives a bare domain the
     * scheme the link dialog would have given it and [isOpenable] lets it through.
     *
     * The allow-list is the point: a link's target arrives from a file — an
     * import, a paste, a LAN pull — and an Intent will act on a `file:` or a
     * `javascript:` address as readily as it opens a page, so only the three
     * schemes `quire-core::embed::is_openable` keeps ever reach the system.
     */
    fun openUrl(url: String) {
        if (url.startsWith("quire://page/")) {
            url.removePrefix("quire://page/").toLongOrNull()?.let { openPage(it) }
            return
        }
        val address = withScheme(url)
        if (!isOpenable(address)) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { getApplication<Application>().startActivity(intent) }
            .onFailure { error = "没有程序可以打开 $address" }
    }

    // ─── SPEC §四十一: the organizer's own view state ───────────────────────
    //
    // Which destination, which smart view, which list, which sort, the needle, the
    // two selections, and what the capture sheet is for. All of it is a fact about
    // *the window and the finger*, not about a document — which is why it lives
    // here and not in the library: the desktop keeps it in its `UIState` for the
    // same reason (ADR-0073's rule). Filtering and sorting are then a pure function
    // of this state and the catalog the last reply carried, so a chip press or a
    // keystroke in the search box redraws without a round trip to the backend.
    //
    // It lives on the ViewModel rather than in a `remember` so it survives a
    // rotation: landing back on 今天 with the needle still typed is what a user
    // expects, and a filter that resets itself on a turn of the tablet is a bug
    // nobody would call one. The **draft** is here for the same reason — a capture
    // sheet swiped away mid-sentence must not eat the sentence.

    /**
     * What the floating capture sheet is for. `Closed` is not "no sheet yet" so
     * much as "the sheet is not on screen", which is what makes one piece of state
     * decide the sheet's title, its placeholder, its line count and what ➤ commits.
     */
    sealed interface Compose {
        data object Closed : Compose
        data object NewNote : Compose
        data object NewTask : Compose
        /**
         * A reply to another note. A comment is an ordinary note carrying a
         * reference to the note it comments on, so this variant differs from
         * [NewNote] only in the ref it hands the bridge (ADR-0015).
         */
        data class Comment(val parent: Long) : Compose
    }

    /** 0 笔记（收件箱）· 1 任务. Two destinations, as the drawer lists them. */
    var orgTab by mutableStateOf(ORG_TAB_NOTES)
        private set

    /** Smart view slot: 0 收集箱 · 1 今天 · 2 近七天 · 3 全部 · 4 已完成. */
    var orgView by mutableStateOf(0)
        private set

    /** A stored list's id, or `-1` for "the chip decides". */
    var orgList by mutableStateOf(-1L)
        private set

    /** 0 列表 · 1 平铺（看板）. */
    var orgMode by mutableStateOf(0)
        private set

    /** 0 最新创建 · 1 最新更新 · 2 按内容. */
    var orgNoteSort by mutableStateOf(0)
        private set

    /** 0 默认排序 · 1 最近添加 · 2 反向 · 3 按优先级 · 4 按截止日期. */
    var orgTaskSort by mutableStateOf(0)
        private set

    /** The needle, and whether the bar's 🔍 has revealed the field that holds it. */
    var orgQuery by mutableStateOf("")
        private set

    var orgSearchOpen by mutableStateOf(false)
        private set

    /** Whether the list shows the finished rows the views hide. */
    var orgShowDone by mutableStateOf(false)
        private set

    /**
     * 回收站 (core ADR-0003): the *list* turned over — the bin holds the half the
     * user is standing on, not a kind of its own. Session state, so it writes
     * nothing, exactly like every other "what am I looking at" here.
     */
    var orgBin by mutableStateOf(false)
        private set

    /**
     * The tag filter's *include* half: the path being kept; `""` is no filter.
     * Shared by both tabs — the same question asked of whichever half is showing —
     * so it is one field rather than one per page.
     */
    var orgTag by mutableStateOf("")
        private set

    /**
     * The tag filter's *exclude* half: the paths being hidden, each hiding its own
     * subtree. The desktop's `org_excluded`. A row carrying a tag at or under a
     * hidden path is not drawn, which is what makes 反向筛选 more than the include
     * half turned around — the two are asked and answered separately.
     */
    var orgExcluded by mutableStateOf<Set<String>>(emptySet())
        private set

    /** The open task, or `-1` for the list. */
    var orgTaskSel by mutableStateOf(-1L)
        private set

    /**
     * The open note, or `-1` for the list. A note opens on a **page of its own**
     * rather than in the capture sheet (ADR-0015), so this is the note half of
     * what `orgTaskSel` is to 任务. Since the 单击只选中 round (ADR-0031) its
     * writers are the menu's 详情 / 详细信息, the reply jumps and the comment
     * rows — **never a tap on a card**.
     */
    var orgNoteSel by mutableStateOf(-1L)
        private set

    /**
     * The lit row: the note a tap points at, and **all** a tap does (ADR-0031).
     * The open note and the lit one are two values on purpose — a list that
     * replaced itself on every look is a list that cannot be read — and the lit
     * row is what the list paints, through [OrgModel.notes]' `selected`.
     */
    var orgNoteLit by mutableStateOf(-1L)
        private set

    /**
     * 详细信息 asked for on the way in: the menu's 详细信息 opens the note page
     * with the sheet already up, the way 详情 opens it with it down. Written by
     * every [orgSelectNote], so a jump to another row from an open page cannot
     * inherit the sheet the arrival before it asked for.
     */
    var orgNoteDetailsOpen by mutableStateOf(false)
        private set

    /**
     * The open note's edit mode. Owned here rather than by the page for the same
     * reason [orgNoteSel] is: the top bar's 编辑/完成 buttons live in the shell,
     * and a turn of the tablet must not silently drop half a sentence.
     */
    var orgNoteEditing by mutableStateOf(false)
        private set

    /** The text being edited, written on every keystroke like the composer's draft. */
    var orgNoteEditDraft by mutableStateOf("")
        private set

    /** The capture sheet's state, and the text in it. */
    var orgCompose by mutableStateOf<Compose>(Compose.Closed)
        private set

    var orgDraft by mutableStateOf("")
        private set

    /** The note or task whose ⋯ menu is open. */
    var orgNoteMenu by mutableStateOf<Long?>(null)
        private set

    var orgTaskMenu by mutableStateOf<Long?>(null)
        private set

    /**
     * A row a create just made, waiting for the caret.
     *
     * The new row's id is not knowable before its reply — the Rust side allocates
     * it — so the UI cannot ask for it, it has to be told. Found by difference
     * against the catalog the previous reply carried, which is exact rather than
     * the usual "the highest id, probably" guess; the same trick
     * [pendingFocus] uses for blocks.
     */
    var orgFocus by mutableStateOf<Long?>(null)
        private set

    fun consumeOrgFocus() {
        orgFocus = null
    }

    /**
     * The note a send just made, waiting for the list to scroll to it.
     *
     * ➤ on the capture sheet answers with the whole catalog, and the new row is
     * found by difference — the same trick [orgFocus] uses — but a note does not
     * take a caret: it takes a place on the list the finger is already on. The
     * id is cleared by the list once it has scrolled there
     * ([consumeOrgScrollToNote]), so a rotation does not scroll again.
     */
    var orgScrollToNote by mutableStateOf(-1L)
        private set

    fun consumeOrgScrollToNote() {
        orgScrollToNote = -1L
    }

    /**
     * Go to 收件箱, with nothing selected and nothing filtered.
     *
     * Arriving here is the one moment the reference app opens its input box by
     * itself, gated on the library's 启动时自动弹出输入框 row (`auto_input`, on
     * unless it has been turned off) — so the capture overlay is opened *after* the
     * reset, which would otherwise close it again. The ＋ and this call are the same
     * `openNoteComposer`, so the tag pre-fill below applies either way.
     */
    fun openNotes() {
        openDestination(ORG_TAB_NOTES)
        if (autoInputOnStart) openNoteComposer()
    }

    /** Go to 任务, on the same terms. No such setting: the reference has none there. */
    fun openTasks() = openDestination(ORG_TAB_TASKS)

    private fun openDestination(tab: Int) {
        orgTab = tab
        orgList = -1
        orgTag = ""
        orgExcluded = emptySet()
        // The bin belongs to the *window*, but arriving at a destination is not
        // where it should still be open: 收件箱 means the inbox.
        orgBin = false
        orgQuery = ""
        orgSearchOpen = false
        orgNoteMenu = null
        orgTaskMenu = null
        orgCompose = Compose.Closed
        orgTaskSel = -1
        orgNoteSel = -1
        orgNoteLit = -1
        orgNoteDetailsOpen = false
        orgNoteEditing = false
        orgNoteEditDraft = ""
        // A selection does not cross destinations: the ids a page picked mean
        // nothing to the other one.
        orgSelecting = false
        orgSelection = emptySet()
    }

    fun orgPickView(view: Int) {
        orgView = view.coerceIn(0, 4)
        orgList = -1
        // Picking a view is leaving the bin: 回收站 is a mode *over* the list, and
        // "today's tasks" is not a question about a bin.
        orgBin = false
    }

    fun orgPickList(list: Long) {
        orgList = list
        // A list is a place and the bin is a place: picking one leaves the other.
        orgBin = false
    }

    fun orgPickMode(mode: Int) {
        orgMode = mode.coerceIn(0, 1)
    }

    fun orgPickNoteSort(sort: Int) {
        orgNoteSort = sort.coerceIn(0, 2)
    }

    fun orgPickTaskSort(sort: Int) {
        orgTaskSort = sort.coerceIn(0, 4)
    }

    fun orgSetQuery(query: String) {
        orgQuery = query
    }

    fun toggleOrgSearch() {
        orgSearchOpen = !orgSearchOpen
        // Closing the field clears the needle with it: a filter nobody can see is
        // the worst of both, and the reference app hides the field the same way.
        if (!orgSearchOpen) orgQuery = ""
    }

    fun closeOrgSearch() {
        orgSearchOpen = false
        orgQuery = ""
    }

    fun orgPickTag(tag: String) {
        orgTag = tag
        // The tag row's counts are the *live* rows', so picking one leaves the bin —
        // for the same reason picking a view does.
        orgBin = false
    }

    /**
     * Step the tag filter up one level: `项目/工作` → `项目` → no filter. The
     * reference app's ↑ on its filter bar, which is also how the top level is
     * reached without a chip for it.
     */
    fun orgTagUp() {
        orgTag = OrgModel.tagParentPath(orgTag).orEmpty()
    }

    /**
     * ⊖ on a tag chip: add or remove the path from the hidden set — the filter's
     * other half, and not the include half turned around. Hiding `项目` hides its
     * subtree and leaves `项目2` alone, and the include path is untouched, so a
     * user can keep one path and hide another at the same time.
     */
    fun orgToggleTagExcluded(path: String) {
        if (path.isEmpty()) return
        orgExcluded = if (path in orgExcluded) orgExcluded - path else orgExcluded + path
    }

    /**
     * 清除筛选: both halves of the tag filter at once — the bar's ✕ and the overflow
     * menu's 清除过滤 reach this. The needle is deliberately separate: the search
     * field's own ✕ is where a search is cleared.
     */
    fun orgClearFilters() {
        orgTag = ""
        orgExcluded = emptySet()
    }

    fun orgToggleShowDone() {
        orgShowDone = !orgShowDone
    }

    /**
     * 回收站's own door: one flag, and the list beneath it swaps to the binned half
     * the user is standing on. 多选 leaves with it — a pick is a set of rows on a
     * list, and the bin is not that list.
     */
    fun orgToggleBin() {
        orgBin = !orgBin
        if (orgBin) orgStopSelecting()
    }

    /**
     * 恢复: one row out of the bin, back where it was. Which half the id names is
     * the page's own tab, exactly as the row's verbs already are.
     */
    fun orgRestore(id: Long) =
        act { if (orgTab == ORG_TAB_TASKS) bridge.orgRestoreTask(id) else bridge.orgRestoreNote(id) }

    /** 彻底删除: the one write that removes a row. Its undo is the only way back. */
    fun orgPurge(id: Long) =
        act { if (orgTab == ORG_TAB_TASKS) bridge.orgPurgeTask(id) else bridge.orgPurgeNote(id) }

    /** 清空回收站: the whole half on screen, as **one** undo step. */
    fun orgEmptyBin() = act { bridge.orgEmptyBin(orgTab == ORG_TAB_TASKS) }

    // ─── 多选 ────────────────────────────────────────────────────────────────
    //
    // A selection is a *mode*, the way the reference app models it: the toolbar
    // becomes the selection's own bar while it is on, and leaving it drops what
    // was picked. The ids live here rather than in the page so a rotation keeps
    // them, and they are always ids — never rows — so a row that a filter hides
    // is still selected when the filter comes off.

    /** Whether the page is picking rows rather than showing them. */
    var orgSelecting by mutableStateOf(false)
        private set

    /** The ids picked, in the page that is selecting. */
    var orgSelection by mutableStateOf<Set<Long>>(emptySet())
        private set

    /** A long press on a row: start selecting, with that row already picked. */
    fun orgStartSelecting(id: Long) {
        orgSelecting = true
        orgSelection = setOf(id)
    }

    /** 多选 from the ⋯ menu: the mode, with nothing picked yet. */
    fun orgBeginSelecting() {
        orgSelecting = true
        orgSelection = emptySet()
    }

    fun orgStopSelecting() {
        orgSelecting = false
        orgSelection = emptySet()
    }

    fun orgToggleSelected(id: Long) {
        orgSelection = if (id in orgSelection) orgSelection - id else orgSelection + id
    }

    /** 全选 over what the page is showing — the filter decides, as it does for 复制全部. */
    fun orgSelectAll(ids: Collection<Long>) {
        orgSelection = ids.toSet()
    }

    /**
     * 删除 on a selection: one deferred batch, so the whole selection is one 撤销
     * away and nothing is sent until the window closes (ADR-0015).
     */
    fun orgDeleteSelected(isTask: Boolean) {
        val ids = orgSelection.toSet()
        if (ids.isEmpty()) return
        orgStopSelecting()
        deferDelete(ids, isTask)
    }

    /** 完成 on a selection: each row is ticked on its own, as the reference app's PUTs are. */
    fun orgCompleteSelected(done: Boolean) {
        val ids = orgSelection.toSet()
        orgStopSelecting()
        for (id in ids) act { bridge.orgTaskDone(id, done) }
        // One bar for the batch, and its 撤销 unticks every row it covered.
        offerChange(ids, done)
    }

    /** `-1` closes the detail — the back gesture, and the back chevron. */
    fun orgSelectTask(id: Long) {
        orgTaskSel = id
    }

    fun orgSelectRow(id: Long) {
        orgTaskSel = id
    }

    fun orgOpenTaskMenu(id: Long) {
        orgTaskMenu = id
    }

    fun closeTaskMenu() {
        orgTaskMenu = null
    }

    fun orgOpenNoteMenu(id: Long) {
        // The highlight follows the question (ADR-0031): the menu's verbs act on
        // the note it was opened for, and the row lighting as the menu arrives is
        // what says which one that is.
        orgNoteLit = id
        orgNoteMenu = id
    }

    fun closeNoteMenu() {
        orgNoteMenu = null
    }

    // ─── the capture sheet ──────────────────────────────────────────────────

    /**
     * The round ＋ on 收件箱. A tag filter is pre-filled into the field, which is the
     * reference app's own habit and the same one 任务's ＋ keeps: a note written while
     * looking at `#工作` starts with `#工作` in it, so the row lands in the filter it
     * was made in. The preset is a `#token` rather than a tag stapled onto the note,
     * so ➤ reads it back through the one token rule the user's own typing goes
     * through — and the caret starts after it (see `CaptureOverlay`).
     */
    fun openNoteComposer() {
        orgCompose = Compose.NewNote
        orgDraft = composerSeed()
    }

    /**
     * What a fresh composer's field starts with: the draft already in hand, and
     * otherwise the tag filter as a `#token ` (see [openNoteComposer]). The order is
     * the reference app's — "cached draft > tag preset" — because a sheet dismissed
     * mid-sentence must not eat the sentence, while an empty one has nothing better
     * to show than the filter it was opened under.
     */
    private fun composerSeed(): String = when {
        orgDraft.isNotEmpty() -> orgDraft
        orgTag.isNotEmpty() -> "#$orgTag "
        else -> ""
    }

    /**
     * Open a note on a **page of its own** (ADR-0015), the way the reference app
     * edits a note. A tap on a card is not one of this function's callers any
     * more: pointing only lights the row ([orgMarkNote]), and the page is the
     * menu's 详情 / 详细信息 — the pair the desktop's ADR-0137 named, which
     * is why `details` exists (the page arrives with the sheet already up).
     */
    fun orgSelectNote(id: Long, details: Boolean = false) {
        orgNoteSel = id
        orgNoteDetailsOpen = details
        orgNoteEditing = false
        orgNoteEditDraft = ""
        orgNoteMenu = null
    }

    /**
     * A tap on a note card: **the first tap lights the row, a second tap on the
     * same row opens it** (ADR-0031).
     *
     * Opening the page used to be the only door, which meant reading a list meant
     * leaving it five times; the desktop took the raise off its click for the same
     * reason. So the tap parks the selection where you were looking, and the
     * second one commits — a tap on a *different* row moves the light instead of
     * opening anything, so scrolling a long list does not stack up pages nobody
     * asked for. The lit row is also what the ⋯ menu's verbs are seen to act on.
     *
     * The lit row is a paint fact and nothing more: the list derives its rows
     * from the catalog, and folding `orgNoteLit` into that would rebuild all
     * sixty-two of them on every tap — which is what made a fast scroll stutter
     * every time it crossed a row that had been tapped.
     */
    fun orgMarkNote(id: Long) {
        // **A tap lights the row; a second tap on the same row opens it.**
        //
        // The page used to be the only door, and the list is for reading and
        // choosing — so the first tap parks the selection where you were looking
        // and the second one commits. Tapping a *different* row moves the light
        // rather than opening anything, which is what keeps a scroll through a
        // long list from turning into a pile of pages nobody asked for.
        if (orgNoteLit == id) {
            orgSelectNote(id)
        } else {
            orgNoteLit = id
        }
    }

    /**
     * The note page's ← and the back gesture: the page goes, and the highlight
     * goes with it — putting the selection down is what closing the page is, the
     * same rule the desktop's ✕ states.
     */
    fun orgCloseNote() {
        orgNoteSel = -1
        orgNoteLit = -1
        orgNoteDetailsOpen = false
        orgNoteEditing = false
        orgNoteEditDraft = ""
    }

    /** 编辑 on the note's own bar: the body becomes a field, seeded from the note. */
    fun orgBeginNoteEdit() {
        val note = view?.org?.notes?.firstOrNull { it.id == orgNoteSel } ?: return
        orgNoteEditDraft = note.body.ifEmpty { note.title }
        orgNoteEditing = true
    }

    fun orgSetNoteEditDraft(text: String) {
        orgNoteEditDraft = text
    }

    /** 取消: the draft is dropped and the note is left as it was. */
    fun orgCancelNoteEdit() {
        orgNoteEditing = false
        orgNoteEditDraft = ""
    }

    /** 完成: one command, so the edit is one press of 撤销 away like any other write. */
    fun orgCommitNoteEdit() {
        val id = orgNoteSel
        val body = orgNoteEditDraft.trim()
        orgNoteEditing = false
        orgNoteEditDraft = ""
        if (id >= 0 && body.isNotEmpty()) orgNoteContent(id, body)
    }

    fun orgOpenNoteDetails() {
        orgNoteDetailsOpen = true
    }

    fun orgCloseNoteDetails() {
        orgNoteDetailsOpen = false
    }

    /** The note page's 评论, and a comment row's ＋: the capture overlay, in reply mode. */
    fun openCommentComposer(parent: Long) {
        orgCompose = Compose.Comment(parent)
        orgDraft = ""
    }

    /**
     * The round ＋ on 任务. A tag filter is pre-filled into the field, which is the
     * reference app's own habit: a task added while looking at `#工作` starts with
     * `#工作` in it, so the row lands in the filter it was made in.
     */
    fun openTaskComposer() {
        orgCompose = Compose.NewTask
        orgDraft = composerSeed()
    }

    fun orgCloseComposer() {
        orgCompose = Compose.Closed
    }

    fun orgSetDraft(text: String) {
        orgDraft = text
    }

    fun orgClearDraft() {
        orgDraft = ""
        orgCompose = Compose.Closed
    }

    // ─── the organizer's writes ─────────────────────────────────────────────

    /**
     * A create, plus "open what it made": the ＋ makes a row nobody has to name
     * first, so the row's own form had better be the next thing on screen. The
     * new id is found by difference, exactly as a new block's is.
     */
    private fun orgCreate(
        idsOf: (OrgCatalog) -> List<Long>,
        action: () -> Reply,
        select: (Long) -> Unit,
    ) {
        val known = view?.org?.let(idsOf)?.toHashSet() ?: emptySet()
        viewModelScope.launch {
            val reply = withContext(bridgeDispatcher) { runCatching(action) }
            reply
                .onSuccess { result ->
                    apply(result)
                    if (result is Reply.Updated) {
                        val fresh = idsOf(result.view.org).firstOrNull { it !in known }
                        if (fresh != null) {
                            select(fresh)
                            orgFocus = fresh
                        }
                    }
                }
                .onFailure { error = it.message ?: it.toString() }
        }
    }

    /**
     * ➤ on a new note. The tags are read out of the text — its `#tokens` — and
     * both travel in **one** command, so a note the user typed is one press of 撤销
     * away. The derivation is [MarkdownText]'s, which is where the toolbar's rules
     * live and where they are tested.
     *
     * The reply's new row is found by difference and handed to the list as
     * [orgScrollToNote] — lit (`orgNoteLit`) and scrolled to, so the row the send
     * just made is the one on screen rather than wherever the list happened to
     * stand (ADR-0031's lit row is what the card then paints).
     */
    fun orgAddNote(body: String) {
        val known = view?.org?.notes?.mapTo(HashSet()) { it.id } ?: emptySet()
        viewModelScope.launch {
            val reply = withContext(bridgeDispatcher) {
                runCatching { bridge.orgAddNote(body, MarkdownText.tagString(body)) }
            }
            reply
                .onSuccess { result ->
                    apply(result)
                    if (result is Reply.Updated) {
                        result.view.org.notes.firstOrNull { it.id !in known }?.let { fresh ->
                            orgNoteLit = fresh.id
                            orgScrollToNote = fresh.id
                        }
                    }
                }
                .onFailure { error = it.message ?: it.toString() }
        }
    }

    /**
     * ➤ in reply mode: a note whose `ref` is the note it answers. One command, so
     * a comment and its ref are one press of 撤销 away like any other row.
     */
    fun orgComment(parent: Long, body: String) =
        act { bridge.orgAddComment(parent, body, MarkdownText.tagString(body)) }

    /** ➤ on an open note: the same single command, with the row's own id. */
    fun orgNoteContent(note: Long, body: String) =
        act { bridge.orgNoteContent(note, body, MarkdownText.tagString(body)) }

    /**
     * ➤ on a new task. 今天 is a *date* view, so a task typed into it is due today
     * — the only reading of "today" that survives the next rebuild — and the
     * deadline is decided here, by the view the field was opened from.
     */
    fun orgComposeTask(text: String) = act {
        val line = text.replace(Regex("\\s+"), " ").trim()
        bridge.orgQuickAdd(
            list = orgList,
            title = line,
            tags = taskTags(line),
            due = if (orgView == ORG_VIEW_TODAY) OrgModel.Dates.now().today else null,
        )
    }

    /**
     * A new task's tags: the `#tokens` in what was typed **plus** the tag filter it
     * was made under. The merge is the reference app's own — `(tags +
     * listOfNotNull(currentTag)).distinct()` — and it is what makes the pre-filled
     * preset more than a suggestion: a task added while looking at 工作 stays in 工作
     * even if the preset was edited or deleted away.
     */
    private fun taskTags(line: String): String {
        val typed = MarkdownText.tagTokens(line)
        val tags = if (orgTag.isEmpty() || orgTag in typed) typed else typed + orgTag
        return tags.joinToString(", ")
    }

    /**
     * A board column's ＋: add straight into *that* column's list rather than into
     * whatever the chips are on, because the board shows every list at once.
     */
    fun orgQuickAddTo(list: Long, title: String) = act {
        bridge.orgQuickAdd(list, title, taskTags(title), null)
    }

    fun orgToggleNotePinned(note: Long, pinned: Boolean) = act { bridge.orgNotePinned(note, pinned) }

    /**
     * Delete a note — **deferred** (ADR-0015). The row is hidden the moment this
     * is called and the real command only goes out when the 撤销 bar's three
     * seconds run out, so 撤销 has nothing to reverse: it just drops the batch.
     * Nothing reaches the organizer's stack until it commits, which is what keeps
     * an undone delete from leaving a step behind.
     */
    fun orgDeleteNote(note: Long) {
        orgNoteMenu = null
        if (orgNoteSel == note) orgNoteSel = -1
        if (orgNoteLit == note) orgNoteLit = -1
        deferDelete(setOf(note), isTask = false)
    }

    /**
     * 转为待办: the note becomes a task and the note goes — the reference app's own
     * migration, offered from the note's ⋯ and from its page. The title is the
     * note's first line with its markdown stripped ([OrgModel.taskTitle]), the body
     * travels whole as the task's 备注, and the tags come along.
     *
     * It lands in 收集箱, as the reference app's does when no list is in hand. The
     * note's removal is the same **deferred** delete every other delete uses — the
     * row vanishes at once and the bar says what happened, so 撤销 is the way back;
     * nothing is sent until the window closes, which is what keeps a half-done
     * conversion out of the library.
     */
    fun orgConvertToTask(note: Long) {
        val row = view?.org?.notes?.firstOrNull { it.id == note } ?: return
        orgNoteMenu = null
        if (orgNoteSel == note) orgNoteSel = -1
        if (orgNoteLit == note) orgNoteLit = -1
        val title = OrgModel.taskTitle(row)
        val body = row.body
        val known = view?.org?.tasks?.mapTo(HashSet()) { it.id } ?: emptySet()
        viewModelScope.launch {
            val reply = withContext(bridgeDispatcher) {
                runCatching { bridge.orgQuickAdd(0L, title, row.tags.joinToString(", "), null) }
            }
            reply
                .onSuccess { result ->
                    apply(result)
                    val fresh = (result as? Reply.Updated)?.view?.org?.tasks
                        ?.firstOrNull { it.id !in known }
                    // The body is what the note *was*: it is carried over rather than
                    // repeated as the title.
                    if (fresh != null && body.isNotEmpty() && body != title) {
                        act { bridge.orgTaskNotes(fresh.id, body) }
                    }
                }
                .onFailure { error = it.message ?: it.toString() }
        }
        deferDelete(setOf(note), isTask = false, message = "已转为待办")
    }

    fun orgTaskTitle(task: Long, title: String) = act { bridge.orgTaskTitle(task, title) }

    fun orgTaskNotes(task: Long, notes: String) = act { bridge.orgTaskNotes(task, notes) }

    /**
     * Tick a task. The write lands at once — the row has to move for the tap to
     * feel like anything — and the bar offers to put it back (ADR-0033).
     */
    fun orgToggleTaskDone(task: Long, done: Boolean) {
        act { bridge.orgTaskDone(task, done) }
        offerChange(setOf(task), done)
    }

    fun orgTaskPriority(task: Long, slot: Int) = act { bridge.orgTaskPriority(task, slot) }

    /** ISO, or `""` to clear. A value the core cannot read is refused there. */
    fun orgTaskDue(task: Long, due: String) = act { bridge.orgTaskDue(task, due) }

    fun orgTaskRepeat(task: Long, slot: Int) = act { bridge.orgTaskRepeat(task, slot) }

    fun orgTaskTags(task: Long, tags: String) = act { bridge.orgTaskTags(task, tags) }

    /** The row menu's 移动到, the detail page's 清单 chips, and the board's cross-column drop. */
    fun orgMoveTask(task: Long, list: Long) = act { bridge.orgTaskList(task, list) }

    /** The task half of the same deferred delete; see [orgDeleteNote]. */
    fun orgDeleteTask(task: Long) {
        orgTaskSel = -1
        orgTaskMenu = null
        deferDelete(setOf(task), isTask = true)
    }

    fun orgSubtaskAdd(task: Long) = act { bridge.orgSubtaskAdd(task) }

    fun orgSubtaskTitle(task: Long, subtask: Long, title: String) =
        act { bridge.orgSubtaskTitle(task, subtask, title) }

    fun orgSubtaskDone(task: Long, subtask: Long, done: Boolean) =
        act { bridge.orgSubtaskDone(task, subtask, done) }

    fun orgSubtaskDelete(task: Long, subtask: Long) =
        act { bridge.orgSubtaskDelete(task, subtask) }

    /** A new list, and the chip it makes becomes the one that is lit. */
    fun orgCreateList(name: String = "") = orgCreate(
        idsOf = { org -> org.lists.map { it.id } },
        action = { bridge.orgCreateList(name) },
    ) { orgList = it }

    fun orgListName(list: Long, name: String) = act { bridge.orgListName(list, name) }

    fun orgListColor(list: Long, slot: Int) = act { bridge.orgListColor(list, slot) }

    /**
     * Delete a list. Its tasks are not lost — the command files them in the inbox
     * in the same undoable step, which is why the confirm dialog says so.
     */
    fun orgDeleteList(list: Long) {
        if (orgList == list) orgList = -1
        act { bridge.orgDeleteList(list) }
    }

    /**
     * 指令 (SPEC §四十一): one batch of AI instructions, pasted as
     * `{"operations":[…]}` and applied by the Rust side **in order** and as **one**
     * undo step. `isTask` names the half the paste is for — the two halves take
     * different actions, and a batch of task actions on the notes half is refused
     * action by action rather than by the batch.
     *
     * The reply's own line — `指令完成：成功 N / 失败 M` — is forced into the notice
     * bar rather than left to the change-detection every other reply uses: a second
     * batch with the same counts is still a second batch, and a bar that stayed
     * silent about it would read as a paste that did nothing.
     */
    fun orgRunCommands(isTask: Boolean, json: String) = command { bridge.orgCommands(isTask, json) }

    // ─── LAN sync ───────────────────────────────────────────────────────────
    //
    // Sync is on when the app opens, not when a page is visited (ADR-0032), so
    // the engine starts at launch and the transport is pushed to the session as
    // it changes. The verbs below are the 同步 page's own, each one a whole-view
    // reply; the ordinary one-second tick is what keeps a cycle moving, so
    // nothing here needs a timer.

    fun openSync() = act { bridge.syncState() }

    /**
     * Start the engine and say which transport this device is on.
     *
     * Called once the library is open, and again on every transport change. The
     * transport half is what makes the phone's aggressive cadence conditional on
     * Wi-Fi rather than unconditional; sending it together with the start means
     * the very first round is already at the right cadence rather than one
     * relaxed window late.
     *
     * `kick` is only meaningful on a *change* to Wi-Fi — arriving on Wi-Fi
     * should round immediately rather than finish out a 60-second window — and
     * the caller knows which of the two this is.
     */
    fun syncStart(kick: Boolean = false) = act {
        val context = getApplication<Application>()
        Network.bindProcessToLanWifi(context)
        // The listener's ears: without the lock the driver drops every
        // broadcast/multicast beat, and two Quire devices on the same Wi-Fi
        // never hear each other. Taken once; held for the process's run.
        Network.acquireMulticastLock(context)
        bridge.syncTransport(Network.isOnWifi(context), kick)
        bridge.syncOpen()
    }

    fun syncSetAuto(on: Boolean) = act { bridge.syncSetAuto(on) }

    fun syncSetInterval(seconds: Long) = act { bridge.syncSetInterval(seconds) }

    fun syncSetName(name: String) = act { bridge.syncSetName(name) }

    fun syncPair(id: String) = act { bridge.syncPair(id) }

    fun syncNow(id: String) = act { bridge.syncNow(id) }

    /**
     * The pull-to-refresh in 笔记 and 任务: one round with every paired device.
     *
     * [refresh] rather than [syncNow] is the *intent* here — the user pulled a
     * list that says "my note is not here, go get it", and which of the two
     * peers happened to have it is not a question they asked. A per-peer
     * `syncNow` would put that choice back on them at the moment they least
     * want it.
     */
    fun syncNowAll() = act { bridge.syncNowAll() }

    fun syncForget(id: String) = act { bridge.syncForget(id) }

    /**
     * 扫码接收: one round with the device whose code the camera read.
     *
     * The payload is parsed on the UI side before this is called, so what arrives
     * here is a device with an id and an address — and the bridge's refusal of
     * anything else happens where the message can be read, rather than as a
     * connect timeout against a host that was never there.
     *
     * Everything after this call is the engine's ordinary round, which is what
     * makes a scan worth having: it is the same merge, the same log line and the
     * same shadow as a round the network started by itself.
     */
    fun syncQrPull(id: String, name: String, address: String) =
        act { bridge.syncQrPull(id, name, address) }

    // ─── the floating 撤销 bar ──────────────────────────────────────────────
    //
    // Three shapes reach the bar. A **delete** is optimistic: the row is hidden at
    // once and the real command waits out a window (ADR-0015), so its 撤销 drops a
    // write that never happened — a note, a task, or a whole page tree. A
    // **change already written** — ticking a task — has nothing to wait for,
    // because the row has already moved, so its 撤销 is the inverse write. All
    // three are owned *here* rather than by the screen that asked, which is what
    // lets the bar survive leaving the page — the reference app keeps its pending
    // delete the same way.
    //
    // One `token` counter serves all of them: it makes a timer safe (an undo, or a
    // newer action that replaced the bar, leaves the old timer firing against a
    // token that no longer matches), and it says which offer is the newest —
    // which matters because one host draws one bar.

    /** A delete that has been hidden but not yet sent. */
    data class PendingDelete(
        val token: Long,
        val ids: Set<Long>,
        val isTask: Boolean,
        val message: String,
    )

    var pendingDelete by mutableStateOf<PendingDelete?>(null)
        private set

    private var undoToken = 0L

    /**
     * Hide the rows and start the window. A second delete commits the first.
     *
     * `message` is what the bar says; 转为待办 passes its own, so the bar that
     * appears when a note becomes a task reads as what happened rather than as a
     * deletion.
     */
    private fun deferDelete(ids: Set<Long>, isTask: Boolean, message: String? = null) {
        pendingDelete?.let { commitPendingDelete(it.token) }
        val token = ++undoToken
        pendingDelete = PendingDelete(
            token = token,
            ids = ids,
            isTask = isTask,
            message = message ?: if (isTask) "任务已删除" else "笔记已删除",
        )
        viewModelScope.launch {
            delay(DELETE_UNDO_MS)
            commitPendingDelete(token)
        }
    }

    /** The bar's 撤销: the batch is dropped and nothing was ever sent. */
    fun undoPendingDelete() {
        pendingDelete = null
    }

    /** The window closed (or a newer delete pushed this one out): send it. */
    private fun commitPendingDelete(token: Long) {
        val pending = pendingDelete ?: return
        if (pending.token != token) return
        pendingDelete = null
        for (id in pending.ids) {
            if (pending.isTask) act { bridge.orgDeleteTask(id) } else act { bridge.orgDeleteNote(id) }
        }
    }

    /**
     * A page tree that has been hidden but not yet deleted.
     *
     * The same shape as the organizer's pending delete (ADR-0015): the tree row
     * goes at once, the real command waits out a window, and the bar's 撤销
     * drops a write that never happened. That is the only way to undo a page
     * deletion — `quire-core` has no restore for a deleted page — so this
     * 撤销 is a delete that did not happen, not a delete put back.
     */
    data class PendingPageDelete(
        val token: Long,
        val id: Long,
        val message: String,
    )

    var pendingPageDelete by mutableStateOf<PendingPageDelete?>(null)
        private set

    /**
     * Delete a page and its whole subtree: the tree row goes at once, the bar
     * offers 撤销, and the command only goes out when that window closes.
     *
     * **No question first.** The bar is the question — "你刚做了什么，怎么把它放回去" — and
     * a dialog in front of it would ask the same thing twice, in the worse place:
     * the dialog stops the delete from happening, and the bar is what lets the
     * reader take it back.
     */
    fun deletePage(page: Long) {
        pendingPageDelete?.let { commitPendingPageDelete(it.token) }
        val pages = view?.pages ?: emptyList()
        val hidden = PageTree.subtreeIds(pages, page)
        // The last document stays. A library with no page has no home, and a
        // delete that cannot be undone is not the place to find that out — the
        // desktop refuses the same delete for the same reason.
        if (pages.isNotEmpty() && hidden.size >= pages.size) {
            error = "至少要保留一个页面"
            return
        }
        val token = ++undoToken
        pendingPageDelete = PendingPageDelete(
            token = token,
            id = page,
            message = if (hidden.size > 1) {
                "页面及其 ${hidden.size - 1} 个子页面已删除"
            } else {
                "页面已删除"
            },
        )
        // The document that is on screen leaves with the tree: a reader must not
        // keep reading a page that is already on its way out.
        if (view?.activePage == page) {
            val other = pages.firstOrNull { it.id != page && it.id !in hidden }
            if (other != null) act { bridge.openPage(other.id) }
        }
        viewModelScope.launch {
            delay(DELETE_UNDO_MS)
            commitPendingPageDelete(token)
        }
    }

    /** The bar's 撤销: the page was never deleted, so the tree still has it. */
    fun undoPendingPageDelete() {
        pendingPageDelete = null
    }

    /** The window closed (or a newer delete pushed this one out): send it. */
    private fun commitPendingPageDelete(token: Long) {
        val pending = pendingPageDelete ?: return
        if (pending.token != token) return
        pendingPageDelete = null
        act { bridge.deletePage(pending.id) }
    }

    /** A change that has been written, with the state its rows came from. */
    data class PendingChange(
        val token: Long,
        val ids: Set<Long>,
        val done: Boolean,
        val message: String,
    )

    var pendingChange by mutableStateOf<PendingChange?>(null)
        private set

    /** What the bar shows, and what its 撤销 does, for whichever offer is newest. */
    data class UndoBar(val token: Long, val message: String, val undo: () -> Unit)

    /**
     * The newest of the two windows. Read rather than stored: the two kinds are
     * independent states, and the bar is the one question over them — *what did
     * you just do, and how do you put it back*.
     */
    val undoBar: UndoBar?
        get() = listOfNotNull(
            pendingPageDelete?.let { UndoBar(it.token, it.message, ::undoPendingPageDelete) },
            pendingDelete?.let { UndoBar(it.token, it.message, ::undoPendingDelete) },
            pendingChange?.let { UndoBar(it.token, it.message, ::undoPendingChange) },
        ).maxByOrNull { it.token }

    /**
     * Offer the bar for a tick. `done` is the state the rows were written *to*, so
     * 撤销 writes the one they came from.
     *
     * The window is longer than a delete's on purpose: a delete's is a deadline —
     * after it the row is really gone — while nothing here waits, so the bar can
     * stay up as long as a finger needs to read it and reach the word in it.
     */
    private fun offerChange(ids: Set<Long>, done: Boolean) {
        if (ids.isEmpty()) return
        val token = ++undoToken
        val message = when {
            ids.size > 1 && done -> "已完成 ${ids.size} 项"
            ids.size > 1 -> "已标记为未完成 ${ids.size} 项"
            done -> "任务已完成"
            else -> "已标记为未完成"
        }
        pendingChange = PendingChange(token = token, ids = ids, done = done, message = message)
        viewModelScope.launch {
            delay(CHANGE_UNDO_MS)
            if (pendingChange?.token == token) pendingChange = null
        }
    }

    /** The bar's 撤销 on a written change: every row goes back to where it was ticked from. */
    fun undoPendingChange() {
        val pending = pendingChange ?: return
        pendingChange = null
        for (id in pending.ids) act { bridge.orgTaskDone(id, !pending.done) }
    }

    /**
     * The ➤'s receipt — a toast the shell floats over the page for a moment:
     * *已发送，笔记已保存到列表* and its like. Not a snackbar on purpose: the one
     * host is the 撤销 bar's, and a receipt raising through it would cut an
     * `Indefinite` offer short — the undoable action owns the bar whenever one is
     * live, and the receipt waits for nobody. The `token` lets the same words
     * show twice: a second ➤ must re-raise a toast a first ➤ just lowered, and
     * equal strings would not re-run an effect keyed on the message alone.
     */
    data class Flash(val token: Long, val message: String)

    var flash by mutableStateOf<Flash?>(null)
        private set

    private var flashToken = 0L

    /** Raise the receipt. */
    fun flashSent(message: String) {
        flash = Flash(token = ++flashToken, message = message)
    }

    /** The toast's own clock ran out: take the state down so the next ➤ re-fires. */
    fun clearFlash() {
        flash = null
    }

    /**
     * The ➤'s receipt, waiting for the capture window to be gone.
     *
     * The ➤ writes first and closes the window second; the receipt waits for
     * that second half, because the toast is the page saying what happened and
     * a receipt drawn over the window that just sent is a receipt nobody reads.
     */
    private val stagedReceipt = StagedReceipt()

    /** The ➤ was pressed: the receipt waits for the capture window to close. */
    fun stageFlash(message: String) = stagedReceipt.stage(message)

    /**
     * The capture window is gone: the receipt may land now.
     *
     * The gate is the view model's own — the shell cannot take a receipt while
     * the window is up, so it cannot take one early by mistake.
     */
    fun takeStagedFlash(): String? = stagedReceipt.take(orgCompose == Compose.Closed)

    // ─── the plumbing ───────────────────────────────────────────────────────

    /**
     * Run one bridge call off the main thread, then land its reply on it.
     *
     * The failure path keeps the last good view: a rejected keystroke on a page
     * that just became read-only must not blank the document behind an error.
     */
    private fun act(action: () -> Reply) {
        viewModelScope.launch {
            val reply = withContext(bridgeDispatcher) { runCatching(action) }
            reply
                .onSuccess(::apply)
                .onFailure { error = it.message ?: it.toString() }
        }
    }

    /**
     * `act`, plus: the reply's own line is shown even when it repeats the last.
     * 指令's count is the whole answer a batch has, so two identical batches must
     * both say so.
     */
    private fun command(action: () -> Reply) {
        viewModelScope.launch {
            val reply = withContext(bridgeDispatcher) { runCatching(action) }
            reply
                .onSuccess { result ->
                    apply(result)
                    (result as? Reply.Updated)?.view?.notice
                        ?.takeIf { it.isNotEmpty() }
                        ?.let {
                            notice = it
                            lastNotice = it
                        }
                }
                .onFailure { error = it.message ?: it.toString() }
        }
    }

    /** `act`, plus: put the caret in the block this reply created. */
    private fun actCreatingBlock(action: () -> Reply) {
        val known = view?.blocks?.mapTo(HashSet()) { it.id } ?: emptySet()
        viewModelScope.launch {
            val reply = withContext(bridgeDispatcher) { runCatching(action) }
            reply
                .onSuccess { result ->
                    apply(result)
                    if (result is Reply.Updated) {
                        result.view.blocks.firstOrNull { it.id !in known }?.let { pendingFocus = it.id }
                    }
                }
                .onFailure { error = it.message ?: it.toString() }
        }
    }

    private fun apply(reply: Reply) {
        when (reply) {
            is Reply.Updated -> {
                val previousPage = view?.activePage
                view = reply.view
                if (previousPage != reply.view.activePage || reply.view.board == null) {
                    boardShowDocument = false
                }
                error = null
                adoptNotice(reply.view.notice)
            }
            Reply.Done -> error = null
            is Reply.Failed -> error = reply.message
        }
    }

    /** Show a reply's own line, unless it is the one the bar is already on. */
    private fun adoptNotice(line: String?) {
        if (line.isNullOrEmpty() || line == lastNotice) return
        notice = line
        lastNotice = line
    }

    private fun flush() {
        viewModelScope.launch { withContext(bridgeDispatcher) { bridge.flush() } }
    }

    /**
     * Write, then free. Blocking on purpose: the handle must not be released
     * while a call is still in flight, and the queue at this moment is the last
     * edit of the session — the one thing losing is unforgivable. It costs one
     * SQLite write on the way out of the app.
     */
    override fun onCleared() {
        // Unwatch the network before anything else: the callback holds a
        // `ConnectivityManager` registration for the life of the process, and
        // this is the last point at which we are still in a position to drop it.
        stopWatchingNetwork?.invoke()
        stopWatchingNetwork = null
        if (!closed) {
            closed = true
            runBlocking(bridgeDispatcher) {
                runCatching { bridge.flush() }
                bridge.close()
            }
        }
    }

    private companion object {
        const val TICK_MS = 1_000L
        const val BACKGROUND_SYNC_TICK_MS = 4_000L

        /** How long a deleted row stays recoverable before the real command goes out. */
        const val DELETE_UNDO_MS = 3_000L

        /** How long a ticked task's bar stays up. Nothing commits when it ends. */
        const val CHANGE_UNDO_MS = 5_000L
    }
}

/**
 * The address as the system should be asked to open it: a bare domain gets the
 * scheme the link dialog would have given it, so "example.com/a" opens the page
 * rather than failing as a relative path. A trimmed mirror of
 * `quire-core::embed::with_scheme` — the same rule the desktop's embed card
 * applies before it hands an address out (ADR-0023).
 */
internal fun withScheme(url: String): String {
    val trimmed = url.trim()
    if (trimmed.isEmpty() || trimmed.contains("://") || trimmed.startsWith("mailto:")) return trimmed
    return "https://$trimmed"
}

/**
 * The only addresses this shell will hand to the system: the three schemes
 * `quire-core::embed::is_openable` allows, mirrored. Case-insensitive like the
 * core's own test, so `HTTP://` is still an address a browser understands.
 */
internal fun isOpenable(url: String): Boolean {
    val t = url.trim().lowercase()
    return t.startsWith("http://") || t.startsWith("https://") || t.startsWith("mailto:")
}

/** The short stable string `quire-core` stores a paragraph as. */
const val KIND_PARAGRAPH = "paragraph"

/**
 * SPEC §四十一's smart views, in the order their chips are drawn. Slots and not
 * names: the same five numbers the Slint shell's `UIState.org-view` carries, so
 * the two Android shells ask the same question with the same word.
 */
const val ORG_VIEW_INBOX = 0
const val ORG_VIEW_TODAY = 1
const val ORG_VIEW_WEEK = 2
const val ORG_VIEW_ALL = 3
const val ORG_VIEW_DONE = 4

/** The inbox's sentinel list id: it has no row, so the UI spells it once. */
const val ORG_INBOX = -1L
