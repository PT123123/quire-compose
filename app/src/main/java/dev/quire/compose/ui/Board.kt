package dev.quire.compose.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.quire.compose.QuireViewModel
import dev.quire.compose.bridge.BoardEdgeRow
import dev.quire.compose.bridge.BoardNodeRow
import dev.quire.compose.bridge.BoardView
import dev.quire.compose.bridge.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The fixed Compose geometry. Nothing here is stored or sent to the bridge: the
 * core board keeps only a shape and a grid slot. GPUI chooses its own fixed px
 * sizes; the phone chooses these fixed dp sizes.
 */
private const val CELL_W = 176f
private const val CELL_H = 124f
private const val MARGIN = 36f
private const val MIN_BOARD = 340f
private const val EDGE_HIT = 16f

private fun shapeW(shape: String): Float = when (shape) {
    "circle" -> 88f
    "diamond" -> 88f
    else -> 148f
}

private fun shapeH(shape: String): Float = when (shape) {
    "circle" -> 88f
    "diamond" -> 88f
    else -> 62f
}

private fun nodeX(node: BoardNodeRow): Float =
    MARGIN + CELL_W * node.col + (CELL_W - shapeW(node.shape)) / 2f

private fun nodeY(node: BoardNodeRow): Float =
    MARGIN + CELL_H * node.row + (CELL_H - shapeH(node.shape)) / 2f

private fun nodeRectPx(node: BoardNodeRow, density: Density): Rect {
    val w = with(density) { shapeW(node.shape).dp.toPx() }
    val h = with(density) { shapeH(node.shape).dp.toPx() }
    val x = with(density) { nodeX(node).dp.toPx() }
    val y = with(density) { nodeY(node).dp.toPx() }
    return Rect(x, y, x + w, y + h)
}

private fun boundaryScale(shape: String, dx: Float, dy: Float): Float {
    val hw = shapeW(shape) / 2f
    val hh = shapeH(shape) / 2f
    return when (shape) {
        "diamond" -> 1f / (abs(dx) / hw + abs(dy) / hh)
        "circle" -> 1f / hypot(dx / hw, dy / hh)
        else -> minOf(hw / max(abs(dx), 0.0001f), hh / max(abs(dy), 0.0001f))
    }
}

private data class LinePx(val start: Offset, val end: Offset)

private fun edgeLine(nodes: Map<String, BoardNodeRow>, edge: BoardEdgeRow, density: Density): LinePx? {
    val a = nodes[edge.from] ?: return null
    val b = nodes[edge.to] ?: return null
    val ra = nodeRectPx(a, density)
    val rb = nodeRectPx(b, density)
    val ca = Offset(ra.left + ra.width / 2f, ra.top + ra.height / 2f)
    val cb = Offset(rb.left + rb.width / 2f, rb.top + rb.height / 2f)
    val dx = cb.x - ca.x
    val dy = cb.y - ca.y
    if (abs(dx) < 0.001f && abs(dy) < 0.001f) return null
    val ta = boundaryScale(a.shape, dx, dy)
    val tb = boundaryScale(b.shape, dx, dy)
    return LinePx(Offset(ca.x + dx * ta, ca.y + dy * ta), Offset(cb.x - dx * tb, cb.y - dy * tb))
}

private fun distanceToSegment(p: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val len2 = dx * dx + dy * dy
    if (len2 < 0.001f) return hypot(p.x - a.x, p.y - a.y)
    val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0f, 1f)
    return hypot(p.x - (a.x + dx * t), p.y - (a.y + dy * t))
}

private fun hitEdge(board: BoardView, p: Offset, density: Density): BoardEdgeRow? {
    val nodes = board.nodes.associateBy { it.id }
    var best: Pair<Float, BoardEdgeRow>? = null
    for (edge in board.edges) {
        val line = edgeLine(nodes, edge, density) ?: continue
        val threshold = with(density) { EDGE_HIT.dp.toPx() }
        val d = distanceToSegment(p, line.start, line.end)
        if (d <= threshold && (best == null || d < best.first)) best = d to edge
    }
    return best?.second
}

private fun shapeName(shape: String): String = when (shape) {
    "circle" -> "圆形"
    "diamond" -> "菱形"
    else -> "方形"
}

/**
 * A board page. Nodes and edges are core rows addressed by UUID; the bridge
 * already resolved each node's target title and the page's lock state. Tapping
 * a node selects it, dragging snaps one cell, and the 打开 action is the
 * page-link jump (the desktop's double-click has the same destination).
 */
@Composable
fun BoardScreen(view: View, vm: QuireViewModel) {
    val board = view.board ?: return
    val colors = LocalQuireColors.current
    val density = LocalDensity.current
    var selectedNode by remember(board.uuid) { mutableStateOf<String?>(null) }
    var selectedEdge by remember(board.uuid) { mutableStateOf<String?>(null) }
    var newShape by remember(board.uuid) { mutableStateOf("rectangle") }
    var newDashed by remember(board.uuid) { mutableStateOf(false) }
    var newArrow by remember(board.uuid) { mutableStateOf(true) }
    var connectingFrom by remember(board.uuid) { mutableStateOf<String?>(null) }
    var pickerOpen by remember(board.uuid) { mutableStateOf(false) }

    val selectedNodeRow = board.nodes.firstOrNull { it.id == selectedNode }
    val selectedEdgeRow = board.edges.firstOrNull { it.id == selectedEdge }

    LaunchedEffect(board.nodes) {
        if (selectedNode != null && board.nodes.none { it.id == selectedNode }) selectedNode = null
    }
    LaunchedEffect(board.edges) {
        if (selectedEdge != null && board.edges.none { it.id == selectedEdge }) selectedEdge = null
    }

    val columns = (board.nodes.maxOfOrNull { it.col } ?: 0) + 1
    val rows = (board.nodes.maxOfOrNull { it.row } ?: 0) + 1
    val boardW = max(MIN_BOARD, MARGIN * 2f + CELL_W * columns)
    val boardH = max(340f, MARGIN * 2f + CELL_H * rows)
    val hScroll = rememberScrollState()
    val vScroll = rememberScrollState()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("画板", style = QuireType.ui, color = colors.textPrimary)
            BoardChip("＋ 添加页面", onClick = { pickerOpen = true }, enabled = !view.locked)
            BoardChip(
                "连线",
                active = connectingFrom != null,
                enabled = !view.locked && selectedNodeRow != null,
                onClick = {
                    connectingFrom = if (connectingFrom != null) null else selectedNodeRow?.id
                },
            )
            val edgeDashed = selectedEdgeRow?.dashed ?: newDashed
            val edgeArrow = selectedEdgeRow?.arrow ?: newArrow
            BoardChip(
                "虚线",
                active = edgeDashed,
                enabled = !view.locked,
                onClick = {
                    val next = !edgeDashed
                    if (selectedEdgeRow != null) {
                        vm.boardSetEdge(
                            board.uuid, selectedEdgeRow.from, selectedEdgeRow.to,
                            next, edgeArrow,
                        )
                    } else {
                        newDashed = next
                    }
                },
            )
            BoardChip(
                "箭头",
                active = edgeArrow,
                enabled = !view.locked,
                onClick = {
                    val next = !edgeArrow
                    if (selectedEdgeRow != null) {
                        vm.boardSetEdge(
                            board.uuid, selectedEdgeRow.from, selectedEdgeRow.to,
                            edgeDashed, next,
                        )
                    } else {
                        newArrow = next
                    }
                },
            )
            BoardChip(
                "打开页面",
                enabled = selectedNodeRow?.title != null,
                onClick = { selectedNodeRow?.let { vm.openPage(it.page) } },
            )
            BoardChip(
                "删除",
                enabled = !view.locked && (selectedNodeRow != null || selectedEdgeRow != null),
                onClick = {
                    selectedEdgeRow?.let { vm.boardRemoveEdge(board.uuid, it.id) }
                    selectedNodeRow?.let { vm.boardRemoveNode(board.uuid, it.id) }
                    selectedNode = null
                    selectedEdge = null
                    connectingFrom = null
                },
            )
            BoardChip("文档", onClick = vm::showBoardDocument)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (shape in listOf("rectangle", "circle", "diamond")) {
                BoardChip(
                    shapeName(shape),
                    active = selectedNodeRow?.shape == shape || (selectedNodeRow == null && newShape == shape),
                    enabled = !view.locked,
                    onClick = {
                        newShape = shape
                        selectedNodeRow?.let { vm.boardSetShape(board.uuid, it.id, shape) }
                    },
                )
            }
            Text(
                text = if (view.locked) "页面已锁定" else "点节点选择，拖动吸附网格；点空白处取消选择",
                style = QuireType.caption,
                color = colors.textMuted,
                modifier = Modifier.padding(top = 9.dp),
            )
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val contentW = maxOf(boardW, maxWidth.value)
            val contentH = maxOf(boardH, maxHeight.value)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(hScroll)
                    .verticalScroll(vScroll),
            ) {
                Box(
                    modifier = Modifier
                        .size(contentW.dp, contentH.dp)
                        .background(colors.background.copy(alpha = 0.72f)),
                ) {
                    Canvas(
                        modifier = Modifier
                            .matchParentSize()
                            .pointerInput(board.edges, board.nodes) {
                                detectTapGestures { p ->
                                    val hit = hitEdge(board, p, density)
                                    if (hit != null) {
                                        selectedEdge = hit.id
                                        selectedNode = null
                                        newDashed = hit.dashed
                                        newArrow = hit.arrow
                                    } else {
                                        selectedEdge = null
                                    }
                                }
                            },
                    ) {
                        val nodes = board.nodes.associateBy { it.id }
                        for (edge in board.edges) {
                            val line = edgeLine(nodes, edge, this) ?: continue
                            val selected = edge.id == selectedEdge
                            val color = if (selected) colors.accent else colors.textMuted.copy(alpha = 0.62f)
                            val width = with(this) { (if (selected) 2.dp else 1.2.dp).toPx() }
                            drawLine(
                                color,
                                line.start,
                                line.end,
                                strokeWidth = width,
                                cap = StrokeCap.Round,
                                pathEffect = if (edge.dashed) {
                                    PathEffect.dashPathEffect(floatArrayOf(10f, 9f))
                                } else {
                                    null
                                },
                            )
                            if (edge.arrow) {
                                val angle = atan2(line.end.y - line.start.y, line.end.x - line.start.x)
                                val len = with(this) { 9.dp.toPx() }
                                val half = len * 0.45f
                                val baseX = line.end.x - cos(angle) * len
                                val baseY = line.end.y - sin(angle) * len
                                val path = Path().apply {
                                    moveTo(line.end.x, line.end.y)
                                    lineTo(baseX - sin(angle) * half, baseY + cos(angle) * half)
                                    lineTo(baseX + sin(angle) * half, baseY - cos(angle) * half)
                                    close()
                                }
                                drawPath(path, color)
                            }
                        }
                    }

                    for (node in board.nodes) {
                        val x = nodeX(node)
                        val y = nodeY(node)
                        val w = shapeW(node.shape)
                        val h = shapeH(node.shape)
                        val selected = selectedNode == node.id
                        val missing = node.title == null
                        var drag by remember(node.id, node.col, node.row) { mutableStateOf(Offset.Zero) }
                        Box(
                            modifier = Modifier
                                .offset { IntOffset((with(density) { x.dp.toPx() } + drag.x).roundToInt(), (with(density) { y.dp.toPx() } + drag.y).roundToInt()) }
                                .size(w.dp, h.dp)
                                .pointerInput(node.id, node.col, node.row, view.locked) {
                                    if (!view.locked) {
                                        detectDragGestures(
                                            onDragStart = { drag = Offset.Zero },
                                            onDrag = { change, amount ->
                                                change.consume()
                                                drag += amount
                                            },
                                            onDragEnd = {
                                                val dc = (drag.x / with(density) { CELL_W.dp.toPx() }).roundToInt()
                                                val dr = (drag.y / with(density) { CELL_H.dp.toPx() }).roundToInt()
                                                drag = Offset.Zero
                                                if (dc != 0 || dr != 0) {
                                                    vm.boardMoveNode(
                                                        board.uuid, node.id,
                                                        max(0, node.col + dc), max(0, node.row + dr),
                                                    )
                                                }
                                            },
                                            onDragCancel = { drag = Offset.Zero },
                                        )
                                    }
                                }
                                .clickable {
                                    if (connectingFrom != null) {
                                        if (connectingFrom != node.id) {
                                            vm.boardSetEdge(
                                                board.uuid, connectingFrom!!, node.id,
                                                selectedEdgeRow?.dashed ?: newDashed,
                                                selectedEdgeRow?.arrow ?: newArrow,
                                            )
                                        }
                                        connectingFrom = null
                                        selectedNode = null
                                        selectedEdge = null
                                    } else {
                                        selectedNode = node.id
                                        selectedEdge = null
                                    }
                                },
                        ) {
                            Canvas(Modifier.matchParentSize()) {
                                val fill = if (selected || missing) colors.accent.copy(alpha = if (selected) 0.16f else 0.07f) else colors.surface
                                val stroke = when {
                                    missing -> colors.textMuted.copy(alpha = 0.45f)
                                    selected -> colors.accent
                                    else -> colors.borderStrong
                                }
                                val strokeW = with(this) { (if (selected) 2.dp else 1.dp).toPx() }
                                val inset = strokeW / 2f
                                when (node.shape) {
                                    "circle" -> {
                                        val r = size.minDimension / 2f - inset
                                        drawCircle(fill, r, Offset(size.width / 2f, size.height / 2f))
                                        drawCircle(stroke, r, Offset(size.width / 2f, size.height / 2f), style = Stroke(strokeW))
                                    }
                                    "diamond" -> {
                                        val path = Path().apply {
                                            moveTo(size.width / 2f, inset)
                                            lineTo(size.width - inset, size.height / 2f)
                                            lineTo(size.width / 2f, size.height - inset)
                                            lineTo(inset, size.height / 2f)
                                            close()
                                        }
                                        drawPath(path, fill)
                                        drawPath(path, stroke, style = Stroke(strokeW))
                                    }
                                    else -> {
                                        val radius = with(this) { 12.dp.toPx() }
                                        drawRoundRect(
                                            fill,
                                            topLeft = Offset(inset, inset),
                                            size = Size(size.width - inset * 2f, size.height - inset * 2f),
                                            cornerRadius = CornerRadius(radius, radius),
                                        )
                                        drawRoundRect(
                                            stroke,
                                            topLeft = Offset(inset, inset),
                                            size = Size(size.width - inset * 2f, size.height - inset * 2f),
                                            cornerRadius = CornerRadius(radius, radius),
                                            style = Stroke(strokeW),
                                        )
                                    }
                                }
                            }
                            Text(
                                text = node.title ?: "页面已删除",
                                color = if (missing) colors.textMuted else colors.textPrimary,
                                style = QuireType.caption.copy(
                                    fontSize = if (node.shape == "rectangle") 12.5.sp else 11.5.sp,
                                    textAlign = TextAlign.Center,
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(horizontal = if (node.shape == "rectangle") 12.dp else 19.dp),
                            )
                        }
                    }

                    if (board.nodes.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("画板还是空的", style = QuireType.h3, color = colors.textPrimary)
                            Text(
                                "从页面库添加一个节点，节点大小固定，位置吸附到网格。",
                                style = QuireType.caption,
                                color = colors.textMuted,
                            )
                        }
                    }
                }
            }
        }
    }

    if (pickerOpen) {
        val existingPages = board.nodes.map { it.page }.toSet()
        val candidates = view.pages.filter {
            it.id != view.activePage && it.id !in existingPages
        }
        AlertDialog(
            onDismissRequest = { pickerOpen = false },
            title = { Text("添加到画板", color = colors.textPrimary) },
            text = {
                if (candidates.isEmpty()) {
                    Text("没有可添加的页面：每个现有页面都已在画板中。", color = colors.textMuted)
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(candidates, key = { it.id }) { page ->
                            Text(
                                page.title.ifEmpty { "未命名" },
                                style = QuireType.ui,
                                color = colors.textPrimary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        pickerOpen = false
                                        vm.boardAddNode(board.uuid, page.id, newShape)
                                    }
                                    .padding(vertical = 11.dp, horizontal = 4.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pickerOpen = false }) {
                    Text("关闭", color = colors.accent)
                }
            },
            containerColor = colors.surface,
        )
    }
}

@Composable
private fun BoardChip(
    label: String,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalQuireColors.current
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (active) colors.accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(1.dp, if (active) colors.accent.copy(alpha = 0.55f) else colors.border, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp),
    ) {
        Text(
            label,
            style = QuireType.caption,
            color = if (!enabled) colors.textMuted.copy(alpha = 0.45f) else if (active) colors.accent else colors.textPrimary,
            maxLines = 1,
        )
    }
}
