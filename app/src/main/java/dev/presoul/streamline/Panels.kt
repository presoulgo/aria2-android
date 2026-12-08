@file:OptIn(ExperimentalMaterial3Api::class)

package dev.presoul.streamline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

/** Download piece map: one cell per piece, or per group of pieces shaded by how much of the group is done. */
@Composable
fun PieceMap(bitfield: String, pieces: Int, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val cell = 9.dp
        val gap = 2.dp
        val columns = ((maxWidth + gap) / (cell + gap)).toInt().coerceAtLeast(1)
        val maxCells = columns * 24
        val group = if (pieces <= maxCells) 1 else (pieces + maxCells - 1) / maxCells
        val cells = (pieces + group - 1) / group
        val rows = (cells + columns - 1) / columns
        Canvas(Modifier.fillMaxWidth().height(cell * rows + gap * (rows - 1))) {
            val side = cell.toPx()
            val space = gap.toPx()
            val radius = CornerRadius(2.dp.toPx())
            for (k in 0 until cells) {
                val from = k * group
                val to = minOf(pieces, from + group)
                var have = 0
                for (i in from until to) if (pieceDone(bitfield, i)) have++
                val fraction = have.toFloat() / (to - from)
                val color = if (have == 0) c.surfaceVariant else c.primary.copy(alpha = 0.35f + 0.65f * fraction)
                drawRoundRect(color, Offset((k % columns) * (side + space), (k / columns) * (side + space)), Size(side, side), radius)
            }
        }
    }
}

@Composable
fun PiecesTab(d: Detail, total: Long) {
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (d.pieces <= 0 || d.bitfield.isEmpty()) Hint("还没有分片信息，开始下载后显示")
        else {
            val done = countBits(d.bitfield, d.pieces)
            PieceMap(d.bitfield, d.pieces)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Legend(c.primary, "已下载")
                Spacer(Modifier.width(16.dp))
                Legend(c.surfaceVariant, "未开始")
                if (d.pieces > 1000) {
                    Spacer(Modifier.width(16.dp))
                    Legend(c.primary.copy(alpha = .5f), "部分完成")
                }
            }
            val items = mutableListOf(
                "总片数" to "${d.pieces}",
                "每片大小" to fmt(d.pieceLength),
                "已下载" to "$done 片",
                "连接数" to "${d.connections}",
            )
            if (d.bt) items += listOf(
                "做种数" to "${d.seeders}",
                "上传速度" to "${fmt(d.uploadSpeed)}/s",
                "已上传" to fmt(d.uploaded),
                "分享率" to if (total > 0) String.format(Locale.ROOT, "%.2f", d.uploaded.toDouble() / total) else "0.00",
            )
            MetricGrid(items)
        }
    }
}

@Composable
fun PeersTab(d: Detail) {
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "${d.peers.size} 个节点 · ${d.peers.count { it.seeder }} 个做种 · ${d.connections} 个连接",
            style = MaterialTheme.typography.labelLarge, color = c.onSurfaceVariant,
        )
        if (d.peers.isEmpty()) Hint(if (d.status == "active") "正在寻找节点…" else "任务没有在下载，暂无节点")
        d.peers.take(80).forEach { p ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surfaceContainerHigh).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.address, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(p.client + if (p.seeder) " · 做种" else "", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 1)
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text("↓ ${fmt(p.down)}/s", style = MaterialTheme.typography.labelMedium, color = c.primary)
                        Text("↑ ${fmt(p.up)}/s", style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(
                        progress = { p.progress },
                        modifier = Modifier.weight(1f).height(4.dp),
                        strokeCap = StrokeCap.Round,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(percent(p.progress), style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun ServersTab(d: Detail) {
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "${d.servers.size} 个连接 · 合计 ${fmt(d.servers.sumOf { it.speed })}/s",
            style = MaterialTheme.typography.labelLarge, color = c.onSurfaceVariant,
        )
        if (d.servers.isEmpty()) Hint(if (d.status == "active") "正在建立连接…" else "任务没有在下载，暂无连接")
        d.servers.forEachIndexed { i, s ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surfaceContainerHigh).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("#${i + 1}", style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace), color = c.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Text(s.host, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${fmt(s.speed)}/s", style = MaterialTheme.typography.labelMedium, color = c.primary)
            }
        }
    }
}

/** File list; BitTorrent files can be (de)selected, and a task waiting for a choice starts from here. */
@Composable
fun FilesTab(d: Detail, choosing: Boolean, onApply: (Set<Int>) -> Unit) {
    val c = MaterialTheme.colorScheme
    val selectable = d.bt && d.files.size > 1 && d.status != "complete"
    var picked by remember(d.gid) { mutableStateOf<Set<Int>?>(null) }
    val current = picked ?: d.files.filter { it.selected }.map { it.index }.toSet()
    val chosen = d.files.filter { it.index in current }
    val all = current.size == d.files.size
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (selectable) "已选 ${chosen.size} / ${d.fileCount} 个文件，共 ${fmt(chosen.sumOf { it.length })}" else "${d.fileCount} 个文件",
                Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = c.onSurfaceVariant,
            )
            if (selectable) TextButton(onClick = { picked = if (all) emptySet() else d.files.map { it.index }.toSet() }) {
                Text(if (all) "全不选" else "全选")
            }
        }
        d.files.take(300).forEach { f ->
            val name = f.path.removePrefix(d.dir).trimStart('/').ifEmpty { "正在获取文件名" }
            val progress = if (f.length > 0) f.done.toFloat() / f.length else 0f
            val checked = f.index in current
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceContainerHigh)
                    .then(if (selectable) Modifier.toggleable(value = checked, role = Role.Checkbox, onValueChange = { on ->
                        picked = if (on) current + f.index else current - f.index
                    }) else Modifier)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selectable) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${fmt(f.length)} · ${percent(progress)}", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                }
            }
        }
        if (d.fileCount > 300) Hint("只显示前 300 个文件")
        if (selectable || choosing) Button(
            onClick = { onApply(current); picked = null },
            enabled = current.isNotEmpty() && (choosing || picked != null),
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text(if (choosing) "下载选中的 ${current.size} 个文件" else "应用文件选择") }
    }
}

@Composable
fun StatsCard(s: StatsView) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surfaceContainerLow).padding(18.dp)) {
        Text("下载统计", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        Row {
            Metric("今日下载", fmt(s.today), Modifier.weight(1f))
            Metric("累计下载", fmt(s.total), Modifier.weight(1f))
            Metric("峰值速度", "${fmt(s.peak)}/s", Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        Row {
            Metric("平均速度", "${fmt(s.average)}/s", Modifier.weight(1f))
            Metric("今日完成", "${s.todayDone} 个", Modifier.weight(1f))
            Metric("累计完成", "${s.totalDone} 个", Modifier.weight(1f))
        }
        Spacer(Modifier.height(18.dp))
        val peak = s.week.maxOf { it.second }.coerceAtLeast(1L)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            s.week.forEach { (label, bytes) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.fillMaxWidth().height(maxOf(4.dp, (64f * bytes / peak).dp))
                            .clip(RoundedCornerShape(6.dp)).background(if (bytes > 0) c.primary else c.surfaceVariant),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(label, style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant, maxLines = 1)
                }
            }
        }
        Text(
            "近 7 天下载量",
            Modifier.fillMaxWidth().padding(top = 8.dp),
            style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MetricGrid(items: List<Pair<String, String>>) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surfaceContainerHigh).padding(vertical = 6.dp)) {
        items.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                row.forEach { (k, v) ->
                    Column(Modifier.weight(1f)) {
                        Text(k, style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant)
                        Text(v, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
    Spacer(Modifier.width(6.dp))
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun Hint(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(vertical = 20.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}
