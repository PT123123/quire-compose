package dev.quire.compose.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.quire.compose.QuireViewModel
import dev.quire.compose.bridge.OrgCatalog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 收件箱's second screen: one note, and the notes that answer it.
 *
 * A note opens **here** rather than in the capture overlay (ADR-0015) — the
 * reference app edits a note on a page of its own, and the overlay is for making
 * one thing quickly, not for holding a document open. The page carries the note's
 * body, its tags, its replies, and a 详细信息 sheet; the ⋯ in the row menu is what
 * gets you here.
 *
 * **A comment is a note.** There is no second type: a reply is an ordinary note
 * carrying `ref`, and everything on this page — the `↩` preview, the comments list
 * — is a projection of the one catalog. That is what keeps a comment from being
 * able to drift out of the notes list.
 */

/**
 * One note as a card: the text, its tags on an accent line, its age, and a ⋯.
 *
 * The card is a *surface* rather than a divider-separated row — the reference app
 * draws every note as a rounded plate — and the ⋯ is always drawn for the reason
 * this whole shell keeps repeating: a finger cannot hover, so an affordance only a
 * mouse reveals is an affordance a phone does not have.
 *
 * When the note is a reply, a muted `↩ <parent's first line>` row sits under the
 * text and taps through to what it answers.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NoteCardView(
    row: OrgModel.NoteRow,
    preview: (Long) -> String?,
    onClick: () -> Unit,
    onParent: (Long) -> Unit,
    onMenu: () -> Unit,
    /** 点卡片上的一个 #标签 = 进入那个标签的筛选，而不是点亮/打开这张卡片。 */
    onTag: (String) -> Unit = {},
    /** 多选: the page is picking notes, so a tap toggles rather than opens. */
    selecting: Boolean = false,
    selected: Boolean = false,
    /**
     * **This row is the one a tap parked the light on** (ADR-0031).
     *
     * Its own parameter rather than a field of [row], because the list must not
     * rebuild to move it: `row.selected` lives in the `NoteRow` that
     * `OrgModel.notes` derives from the catalog, which is `remember`ed over the
     * whole collection — so a lit row that travelled inside it made every tap
     * refilter and resort all sixty-two rows. Reading it here repaints the two
     * cards whose answer changed and leaves the rest of the list alone.
     */
    lit: Boolean = row.selected,
    onSelect: (() -> Unit)? = null,
    /** A long press *starts* 多选 — a finger cannot hover, so this is the way in. */
    onLongSelect: (() -> Unit)? = null,
) {
    val colors = LocalQuireColors.current
    val gesture = when {
        selecting && onSelect != null -> Modifier.combinedClickable(onClick = onSelect)
        !selecting && onLongSelect != null ->
            Modifier.combinedClickable(onClick = onClick, onLongClick = onLongSelect)
        else -> Modifier.clickable(onClick = onClick)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected || lit) colors.surfaceSelected else colors.card)
            .border(
                1.dp,
                if (selected || lit) colors.accent else colors.plateBorder,
                RoundedCornerShape(12.dp),
            )
            .then(gesture)
            .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = row.content.ifEmpty { "（空白笔记）" },
                style = QuireType.body.copy(fontSize = 15.sp, lineHeight = 22.sp),
                color = colors.textPrimary,
                maxLines = 8,
                overflow = TextOverflow.Ellipsis,
            )
            // Only drawn when the ref resolves: a dangling one paints as an
            // ordinary note rather than as a broken link.
            row.ref?.let { ref -> ParentPreviewRow(ref = ref, preview = preview, onOpen = onParent) }
            if (row.tags.isNotEmpty()) {
                // One tappable chip per tag rather than one dead string: a tap on
                // a tag filters by it, and the child's own clickable wins over the
                // card's gesture, so the card underneath stays the open verb.
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.tags.forEach { tag ->
                        Text(
                            text = OrgModel.tagLabel(tag),
                            style = QuireType.caption.copy(fontSize = 13.sp),
                            color = colors.accentText,
                            maxLines = 1,
                            modifier = Modifier.clickable { onTag(tag) },
                        )
                    }
                }
            }
            Text(
                text = row.whenText,
                style = QuireType.caption,
                color = colors.textMuted,
                modifier = Modifier.fillMaxWidth(),
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
            )
        }
        if (selecting) {
            OrgCheck(checked = selected, size = 22.dp, onToggle = { onSelect?.invoke() })
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.pinned) {
                    Icon(
                        Icons.Default.Star,
                        contentDescription = "已置顶",
                        tint = colors.accentText,
                        modifier = Modifier.size(16.dp),
                    )
                }
                IconButton(onClick = onMenu, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "更多",
                        tint = colors.textMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/**
 * The `↩` line a reply carries: what it answers, and the way to it.
 *
 * The whole row is the target — a phone width has no room for a link inside a
 * line of text — and its content description says so, because `↩` is a glyph a
 * screen reader cannot read.
 */
@Composable
private fun ParentPreviewRow(ref: Long, preview: (Long) -> String?, onOpen: (Long) -> Unit) {
    val colors = LocalQuireColors.current
    val text = preview(ref) ?: return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.sm))
            .background(colors.surfaceSelected)
            .clickable { onOpen(ref) }
            .padding(horizontal = Spacing.sm, vertical = 5.dp)
            .semantics { contentDescription = "查看被引用的笔记" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("↩", style = QuireType.caption, color = colors.accentText)
        Text(
            text = text,
            style = QuireType.caption,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The note page's own bar, in place of 收件箱's toolbar.
 *
 * A note is a page, not a filtered list: search, sort and the tag row have
 * nothing to act on once one is open, so the list's bar is replaced rather than
 * kept above the page. What rides here is ←, the page's name, 编辑 (or
 * 取消/完成 while the body is a field), and the ⋯ menu — which is where 置顶
 * lives, because a word button for one verb crowded the two that are always
 * there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteDetailBar(vm: QuireViewModel) {
    val colors = LocalQuireColors.current
    val catalog = vm.view?.org ?: OrgCatalog.Empty
    val row = remember(catalog, vm.orgNoteSel) { OrgModel.noteDetail(catalog, vm.orgNoteSel) }
    var menuOpen by remember { mutableStateOf(false) }

    TopAppBar(
        title = {
            Text(
                text = if (row?.ref != null) "评论" else "笔记",
                style = QuireType.ui.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 1,
            )
        },
        navigationIcon = {
            // Back leaves the edit first: half a sentence edited in place should
            // not be thrown away by a gesture aimed at the keyboard.
            IconButton(onClick = { if (vm.orgNoteEditing) vm.orgCancelNoteEdit() else vm.orgCloseNote() }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = colors.textSecondary,
                )
            }
        },
        actions = {
            if (vm.orgNoteEditing) {
                TextButton(onClick = vm::orgCancelNoteEdit) {
                    Text("取消", color = colors.textSecondary)
                }
                TextButton(onClick = vm::orgCommitNoteEdit) {
                    Text("完成", color = colors.accentText)
                }
            } else {
                TextButton(onClick = vm::orgBeginNoteEdit) {
                    Text("编辑", color = colors.accentText)
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "更多", tint = colors.textSecondary)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        row?.let { note ->
                            DropdownMenuItem(
                                text = { Text(if (note.pinned) "取消置顶" else "置顶") },
                                onClick = {
                                    menuOpen = false
                                    vm.orgToggleNotePinned(note.id, !note.pinned)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("详细信息") },
                                onClick = {
                                    menuOpen = false
                                    vm.orgOpenNoteDetails()
                                },
                            )
                        }
                    }
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = colors.background,
            titleContentColor = colors.textPrimary,
        ),
    )
}

/**
 * The note's own page: when it was written, its text on a plate, its replies.
 *
 * The body used to sit straight on the page in the page's own ink, with no edge
 * between the two — so the note read as part of the chrome, and the chrome
 * (＋ 评论, the tag row) read as part of the note. It now has a plate: the card's
 * translucent fill and a hairline solved per theme to clear 2.2:1 against the
 * page (`ADR-0036`), the same shape the 编辑 field takes so the page does not
 * reflow when the mode changes.
 *
 * The times used to live only in 详细信息, behind ⋯ and a tap. A page that shows
 * someone's sentences but cannot answer「这是什么时候写的」is half a page.
 */
@Composable
fun NoteDetailPage(row: OrgModel.NoteRow, catalog: OrgCatalog, vm: QuireViewModel) {
    val note = catalog.notes.firstOrNull { it.id == row.id }
    val comments = remember(catalog, row.id) { OrgModel.comments(catalog, row.id) }
    val preview: (Long) -> String? = { id -> OrgModel.parentPreview(catalog, id) }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        // A reply says what it answers, here as on the card.
        row.ref?.let { ref ->
            ParentPreviewRow(ref = ref, preview = preview, onOpen = { vm.orgSelectNote(it) })
        }

        NoteMetaBlock(
            created = note?.created,
            edited = note?.edited,
            pinned = row.pinned,
            length = (note?.body?.ifEmpty { note.title } ?: "").length,
        )

        if (vm.orgNoteEditing) {
            NoteBodyEditor(row = row, vm = vm)
        } else {
            NoteBodyPlate(row = row, onEdit = vm::orgBeginNoteEdit)
        }

        NoteCommentsSection(parent = row.id, comments = comments, vm = vm)
    }

    if (vm.orgNoteDetailsOpen) {
        NoteDetailsSheet(row = row, catalog = catalog, onDismiss = vm::orgCloseNoteDetails)
    }
}

/**
 * 修改 / 创建, and the two facts that qualify them.
 *
 * The label column is the 详细信息 sheet's idiom, so a fact on the page and the
 * same fact in the sheet are the same shape — and it is a *natural* width, not a
 * fixed one: this device runs the system font at 1.45, which makes 12sp「修改」
 * measure 35.dp, and a 32.dp column clipped it to「修」. Both labels are two
 * characters, so the column lines up on its own.
 *
 * The relative age is not here: the card in the list already says「24 分钟前」,
 * and the page is where you go when that is not precise enough. It also has to
 * fit — at this device's 1.45 font scale「修改 2026-11-13 02:14 · 24 分钟前 47 字」
 * measures past the row and came out as「24 分…」, a timestamp with a piece of it
 * bitten off.
 *
 * 创建 is drawn only when it differs from 修改.
 *
 * 置顶 is a word, in the accent: the list already strikes that note (ADR-0031),
 * and a page that is pinned but says nothing is a page whose ordering the reader
 * cannot explain.
 */
@Composable
private fun NoteMetaBlock(
    created: Long?,
    edited: Long?,
    pinned: Boolean,
    length: Int,
) {
    val colors = LocalQuireColors.current
    val born = created != null && edited != null && created != edited
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            MetaLabel("修改")
            Text(
                text = instant(edited),
                style = QuireType.ui,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (pinned) {
                Text("置顶", style = QuireType.caption, color = colors.accentText, maxLines = 1)
            }
            Text("$length 字", style = QuireType.caption, color = colors.textMuted, maxLines = 1)
        }
        if (born) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                MetaLabel("创建")
                Text(
                    text = instant(created),
                    style = QuireType.ui,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun MetaLabel(text: String) {
    val colors = LocalQuireColors.current
    Text(text, style = QuireType.caption, color = colors.textMuted, maxLines = 1)
}

/**
 * The note's text, on a plate.
 *
 * Reading state by default: the body stays selectable for copying, and the
 * editor is a mode rather than the default, so a stray tap cannot mutate the
 * note. A **double** tap is the shortcut to 编辑 — the same second tap the list
 * uses to open 详情, now on the page itself. Only the double tap is claimed;
 * single taps and long presses still belong to text selection.
 */
@Composable
private fun NoteBodyPlate(row: OrgModel.NoteRow, onEdit: () -> Unit) {
    val colors = LocalQuireColors.current
    val empty = row.content.isEmpty()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(row.id) {
                detectTapGestures(onDoubleTap = { onEdit() })
            }
            .clip(RoundedCornerShape(Radius.lg))
            .background(colors.card)
            .border(1.dp, colors.plateBorder, RoundedCornerShape(Radius.lg))
            .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.md, bottom = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        SelectionContainer {
            Text(
                text = row.content.ifEmpty { "（空白笔记）" },
                style = QuireType.body,
                color = if (empty) colors.textMuted else colors.textPrimary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (row.tags.isNotEmpty()) {
            HorizontalDivider(color = colors.divider)
            Text(
                text = row.tags.joinToString("  ") { OrgModel.tagLabel(it) },
                style = QuireType.caption.copy(fontSize = 13.sp),
                color = colors.accentText,
            )
        }
    }
}

/**
 * The note's body while 编辑 is on: the same field the capture sheet draws,
 * seeded with the note, with the markdown keys under it.
 *
 * The field is the reading plate with a caret in it — same radius, same fill,
 * same hairline — so switching modes moves the border not at all.
 *
 * The text is local while it is being typed and mirrored into the view model on
 * every keystroke, so 完成 on the bar reads the last character even though the
 * commit button lives outside this composable.
 */
@Composable
private fun NoteBodyEditor(row: OrgModel.NoteRow, vm: QuireViewModel) {
    val colors = LocalQuireColors.current
    val focus = remember { FocusRequester() }
    var field by remember(row.id, vm.orgNoteEditing) {
        mutableStateOf(TextFieldValue(vm.orgNoteEditDraft, TextRange(vm.orgNoteEditDraft.length)))
    }
    LaunchedEffect(field.text) { vm.orgSetNoteEditDraft(field.text) }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        BasicTextField(
            value = field,
            onValueChange = { field = it },
            textStyle = QuireType.body.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(
                imeAction = ImeAction.Default,
                capitalization = KeyboardCapitalization.Sentences,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp)
                .focusRequester(focus)
                .clip(RoundedCornerShape(Radius.lg))
                .background(colors.card)
                .border(1.dp, colors.plateBorder, RoundedCornerShape(Radius.lg))
                .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.md, bottom = Spacing.md),
        )
        MarkdownToolbar(field = field, onEdit = { field = it })
    }
}

/**
 * The replies on a note's page.
 *
 * A projection, like everything else here: a comment being an ordinary note means
 * this list can never disagree with what is in 收件箱. Each row opens the comment
 * on its own page; the 🗑 deletes it through the same 撤销 window every other
 * delete uses.
 */
@Composable
private fun NoteCommentsSection(
    parent: Long,
    comments: List<OrgModel.NoteRow>,
    vm: QuireViewModel,
) {
    val colors = LocalQuireColors.current
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        HorizontalDivider(color = colors.divider, modifier = Modifier.padding(bottom = Spacing.xxs))
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("评论 ${comments.size}", style = QuireType.caption, color = colors.textMuted)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { vm.openCommentComposer(parent) }) {
                Text("＋ 评论", color = colors.accentText)
            }
        }
        if (comments.isEmpty()) {
            Text("还没有评论", style = QuireType.caption, color = colors.textMuted)
        }
        for (comment in comments) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radius.md))
                    .background(colors.card)
                    .border(1.dp, colors.plateBorder, RoundedCornerShape(Radius.md))
                    .clickable { vm.orgSelectNote(comment.id) }
                    .padding(start = Spacing.md, end = 4.dp, top = Spacing.sm, bottom = Spacing.sm),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = comment.content.ifEmpty { "（空白评论）" },
                        style = QuireType.ui,
                        color = colors.textPrimary,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(comment.whenText, style = QuireType.caption, color = colors.textMuted)
                }
                IconButton(onClick = { vm.orgDeleteNote(comment.id) }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "删除评论",
                        tint = colors.textMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

/**
 * 详细信息: what the core actually holds about a note.
 *
 * The reference app's 历史 / 恢复版本 has **no counterpart here** — `quire-core`
 * keeps one copy of a note and no revisions, so there is no version to list. The
 * sheet says that out loud rather than inventing an empty history list: 撤销 can
 * walk an edit back, but there is nothing dated to restore to.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteDetailsSheet(row: OrgModel.NoteRow, catalog: OrgCatalog, onDismiss: () -> Unit) {
    val colors = LocalQuireColors.current
    val note = catalog.notes.firstOrNull { it.id == row.id }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 12.dp),
        ) {
            OrgSheetHeader(if (row.ref != null) "评论详细信息" else "详细信息")
            DetailRow("编号", row.id.toString())
            DetailRow("创建", instant(note?.created))
            DetailRow("修改", instant(note?.edited))
            DetailRow("标签", if (row.tags.isEmpty()) "无" else row.tags.joinToString(" ") { OrgModel.tagLabel(it) })
            DetailRow("长度", "${(note?.body?.ifEmpty { note.title } ?: "").length} 字")
            DetailRow("置顶", if (row.pinned) "是" else "否")
            DetailRow("引用", row.ref?.toString() ?: "无")
            DetailRow("评论", OrgModel.commentCount(catalog, row.id).toString())
            HorizontalDivider(color = colors.divider, modifier = Modifier.padding(vertical = 6.dp))
            Text(
                text = "没有历史版本：资料库只保存当前这一份，撤销可以回退编辑，但没有按时间恢复的版本。",
                style = QuireType.caption,
                color = colors.textMuted,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    val colors = LocalQuireColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = QuireType.caption, color = colors.textMuted, modifier = Modifier.width(56.dp))
        Text(
            text = value,
            style = QuireType.ui,
            color = colors.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Unix seconds as a local `YYYY-MM-DD HH:mm`, or a dash when there is nothing. */
private fun instant(epochSeconds: Long?): String {
    if (epochSeconds == null) return "—"
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochSeconds * 1_000L))
}
