@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package dev.presoul.streamline

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val messages = Channel<String>(Channel.BUFFERED)
    private var tasks by mutableStateOf<List<Task>>(emptyList())
    private val speedHistory = mutableStateListOf<Long>()
    private var ready by mutableStateOf(false)
    private var showInput by mutableStateOf(false)
    private var input by mutableStateOf("")
    private var uiStarted by mutableStateOf(false)
    private var themeMode by mutableIntStateOf(0)
    private var dynamicColor by mutableStateOf(false)
    private var pureBlack by mutableStateOf(false)
    private var detail by mutableStateOf<Detail?>(null)
    private var stats by mutableStateOf<StatsView?>(null)
    private var turtle by mutableStateOf(false)
    private var turtleKiB by mutableIntStateOf(1024)
    private var chooseFiles by mutableStateOf(true)
    private var clipWatch by mutableStateOf(true)
    private var addOptions by mutableStateOf(AddOptions())
    private var clipOffer by mutableStateOf<String?>(null)
    private var seenNotice = 0L
    private var exporting: String? = null
    private lateinit var trackers: TrackerStore
    private val ui by lazy { getSharedPreferences("ui", 0) }
    private val engine by lazy { Engine(this) }
    @Suppress("DEPRECATION")
    private val versionName by lazy { runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "" }

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { showInput = false; startOp(DownloadService.TORRENT, uri = it, options = addOptions.toJson(false)); askNotifications() }
    }
    private val exporter = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val path = exporting
        exporting = null
        if (path != null && uri != null) io.launch {
            val done = runCatching {
                File(path).inputStream().use { from ->
                    requireNotNull(contentResolver.openOutputStream(uri, "w")).use { from.copyTo(it, 128 * 1024) }
                }
            }.isSuccess
            snack(if (done) "已另存一份" else "另存失败，请检查空间或目标位置")
        }
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val storage = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        exporting = state?.getString("exporting")
        seenNotice = state?.getLong("notice") ?: 0L
        themeMode = ui.getInt("theme", 0)
        dynamicColor = ui.getBoolean("dynamic", false)
        pureBlack = ui.getBoolean("black", false)
        clipWatch = ui.getBoolean("clipboard", true)
        Engine.prefs(this).let {
            turtle = it.getBoolean("turtle", false)
            turtleKiB = it.getInt("turtleKiB", 1024)
            chooseFiles = it.getBoolean("chooseFiles", true)
        }
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        applyBars(when (themeMode) { 1 -> false; 2 -> true; else -> systemDark })
        trackers = TrackerStore(this)
        TrackerWorker.schedule(this)
        io.launch { trackers.refresh(false) }
        if (state == null) accept(intent)
        // Android 8–10 needs this to save into the shared Download/轻流 folder; without it downloads stay in app storage.
        if (state == null && Build.VERSION.SDK_INT <= 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(0).getBoolean("askedStorage", false)) {
            getPreferences(0).edit().putBoolean("askedStorage", true).apply()
            storage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        setContent {
            val dark = isDark(themeMode)
            LaunchedEffect(dark) { applyBars(dark) }
            QingliuTheme(dark, dynamicColor, pureBlack) {
                LaunchedEffect(uiStarted) { if (uiStarted) poll() }
                Home()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("exporting", exporting)
        outState.putLong("notice", seenNotice)
    }
    override fun onStart() {
        super.onStart()
        uiStarted = true
        DownloadService.uiVisible = true
        // Only start aria2 when there is something to resume; otherwise just show the saved history.
        if (!DownloadService.running) {
            if (engine.hasSession()) startOp(DownloadService.INSPECT) else io.launch { DownloadService.preload(this@MainActivity) }
        }
    }
    override fun onStop() { uiStarted = false; DownloadService.uiVisible = false; super.onStop() }
    override fun onDestroy() { io.cancel(); super.onDestroy() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); accept(intent) }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Android 10+ only lets the focused app read the clipboard.
        if (hasFocus && clipWatch && !showInput) checkClipboard()
    }
    /** Offers new links on the clipboard; the clip is read only when it changed, so Android shows its paste notice once per clip. */
    private fun checkClipboard() {
        val desc = getSystemService(ClipboardManager::class.java)?.primaryClipDescription ?: return
        if (desc.timestamp == ui.getLong("clipStamp", 0L)) return
        ui.edit().putLong("clipStamp", desc.timestamp).apply()
        if (!desc.hasMimeType("text/*")) return
        val links = linksIn(clipboardText()).filter { link -> tasks.none { it.source == link } }
        if (links.isNotEmpty()) clipOffer = links.joinToString("\n")
    }
    private fun applyTurtle(on: Boolean) {
        turtle = on
        Engine.prefs(this).edit().putBoolean("turtle", on).apply()
        if (DownloadService.running) startOp(DownloadService.SPEED)
        snack(if (on) "低速模式已开启：${fmt(turtleKiB * 1024L)}/s" else "已恢复不限速")
    }
    private fun applyTurtleKiB(kib: Int) {
        turtleKiB = kib
        Engine.prefs(this).edit().putInt("turtleKiB", kib).apply()
        if (turtle && DownloadService.running) startOp(DownloadService.SPEED)
    }

    /** Mirrors the service snapshot into Compose state once a second while the UI is visible. */
    private suspend fun poll() {
        var last: String? = null
        var lastDetail: String? = null
        var tick = 0
        while (true) {
            val snapshot = DownloadService.snapshot
            if (snapshot != last) { last = snapshot; tasks = parseTasks(snapshot) }
            if (snapshot != "[]" || tick++ > 0) ready = true
            speedHistory.add(tasks.sumOf { if (it.status == "active") it.speed else 0L })
            if (speedHistory.size > 60) speedHistory.removeAt(0)
            val d = DownloadService.detail
            if (d != lastDetail) { lastDetail = d; detail = parseDetail(d) }
            stats = readStats(this)
            val id = DownloadService.noticeId
            if (id != seenNotice) { seenNotice = id; if (id != 0L) snack(DownloadService.notice) }
            delay(1000)
        }
    }

    private fun applyBars(dark: Boolean) {
        val style = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
        enableEdgeToEdge(style, style)
    }
    private fun accept(i: Intent?) {
        val value = when (i?.action) { Intent.ACTION_VIEW -> i.dataString; Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT); else -> null }
        if (!value.isNullOrBlank()) { input = value.trim(); showInput = true }
    }
    private fun startOp(
        op: String, value: String? = null, uri: Uri? = null, delete: Boolean = false,
        options: String? = null, files: String? = null, position: String? = null,
    ) {
        val i = Intent(this, DownloadService::class.java).setAction(op).putExtra("delete", delete)
        value?.let { i.putExtra("value", it) }
        options?.let { i.putExtra("options", it) }
        files?.let { i.putExtra("files", it) }
        position?.let { i.putExtra("position", it) }
        uri?.let { i.setData(it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        try { startForegroundService(i) } catch (_: RuntimeException) { snack("暂时无法启动下载服务") }
    }
    private fun askNotifications() {
        val p = getPreferences(0)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && !p.getBoolean("asked", false)) {
            p.edit().putBoolean("asked", true).apply()
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    private fun snack(text: String) { if (text.isNotBlank()) messages.trySend(text) }
    private fun files(task: Task): List<File> = runCatching {
        task.paths.map { File(it).canonicalFile }.filter { engine.rootOf(it) != null && it.isFile }
    }.getOrDefault(emptyList())
    private fun export(file: File) { exporting = file.path; exporter.launch(file.name) }
    private fun openFile(file: File) {
        val uri = runCatching { FileProvider.getUriForFile(this, "$packageName.files", file) }.getOrNull()
        if (uri == null) { snack("无法打开该文件"); return }
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (_: ActivityNotFoundException) { snack("没有可以打开此文件的应用") }
    }
    private fun copyText(text: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("链接", text))
        // Android 13+ shows its own confirmation.
        if (Build.VERSION.SDK_INT < 33) snack("链接已复制")
    }
    private fun clipboardText(): String =
        getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()

    @Composable
    private fun Home() {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var detailGid by rememberSaveable { mutableStateOf<String?>(null) }
        var confirm by remember { mutableStateOf<Task?>(null) }
        var pick by remember { mutableStateOf<Pair<List<File>, Boolean>?>(null) }
        val snackbar = remember { SnackbarHostState() }
        val runningList = rememberLazyListState()
        val finishedList = rememberLazyListState()
        val fabExpanded by remember { derivedStateOf { runningList.firstVisibleItemIndex < 2 } }
        LaunchedEffect(Unit) { for (m in messages) snackbar.showSnackbar(m, withDismissAction = true) }
        BackHandler(tab != 0) { tab = 0 }
        var group by rememberSaveable { mutableIntStateOf(0) }
        var clearing by remember { mutableStateOf(false) }
        // The service fetches pieces, peers and files only for the task whose details are open.
        DisposableEffect(detailGid) {
            DownloadService.focus = detailGid
            onDispose { DownloadService.focus = null }
        }
        LaunchedEffect(clipOffer) {
            val links = clipOffer ?: return@LaunchedEffect
            val count = links.lines().size
            val result = snackbar.showSnackbar(
                if (count > 1) "剪贴板里有 $count 个下载链接" else "剪贴板里有下载链接",
                actionLabel = "下载", withDismissAction = true, duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) { input = links; showInput = true }
            clipOffer = null
        }

        val running = tasks.filter { !it.finished }
        val finished = tasks.filter { it.finished }
        val onOpen: (Task) -> Unit = { detailGid = it.gid }
        val onRemove: (Task) -> Unit = { confirm = it }
        val withFile: (Task, Boolean) -> Unit = { task, saveCopy ->
            val found = files(task)
            when {
                found.isEmpty() -> snack("文件已不存在")
                found.size > 1 -> pick = found to saveCopy
                saveCopy -> export(found.first())
                else -> openFile(found.first())
            }
        }
        val onAction: (Task) -> Unit = { task ->
            when {
                task.choose -> detailGid = task.gid
                task.status == "complete" -> withFile(task, false)
                task.status == "error" -> if (task.source.isNotEmpty()) startOp(DownloadService.RETRY, task.gid) else detailGid = task.gid
                task.status == "paused" -> startOp(DownloadService.RESUME, task.gid)
                else -> startOp(DownloadService.PAUSE, task.gid)
            }
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbar) },
            floatingActionButton = {
                AnimatedVisibility(visible = tab == 0, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                    ExtendedFloatingActionButton(
                        text = { Text("新建下载") },
                        icon = { Icon(Glyph.Add, null) },
                        onClick = { input = ""; showInput = true },
                        expanded = fabExpanded,
                    )
                }
            },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    val busy = running.count { it.status == "active" || it.status == "waiting" }
                    listOf(Triple("下载", Glyph.Download, busy), Triple("已完成", Glyph.Done, 0), Triple("设置", Glyph.Settings, 0))
                        .forEachIndexed { i, (label, icon, badge) ->
                            NavigationBarItem(
                                selected = tab == i,
                                onClick = { tab = i },
                                icon = { BadgedBox(badge = { if (badge > 0) Badge { Text("$badge") } }) { Icon(icon, null) } },
                                label = { Text(label) },
                            )
                        }
                }
            },
        ) { insets ->
            Crossfade(targetState = tab, modifier = Modifier.padding(insets), label = "tab") { page ->
                when (page) {
                    0 -> RunningPage(running, runningList, group, { group = it }, onOpen, onAction, onRemove)
                    1 -> FinishedPage(finished, finishedList, { clearing = true }, onOpen, onAction, onRemove)
                    else -> SettingsPage()
                }
            }
        }

        if (showInput) AddSheet { showInput = false }
        if (clearing) AlertDialog(
            onDismissRequest = { clearing = false },
            icon = { Icon(Glyph.Delete, null) },
            title = { Text("清空已完成和失败的记录？") },
            text = { Text("只清除列表里的记录，已下载的文件会保留。") },
            confirmButton = {
                TextButton(onClick = { startOp(DownloadService.CLEAR); clearing = false }) {
                    Text("清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("返回") } },
        )
        tasks.firstOrNull { it.gid == detailGid }?.let { task ->
            DetailSheet(task, onDismiss = { detailGid = null }, onAction = onAction, onRemove = onRemove, onSaveCopy = { withFile(it, true) })
        }
        confirm?.let { task ->
            val record = task.finished || task.status == "error"
            // Partial data of a cancelled download is useless, so it always goes; finished files are kept unless asked.
            var alsoFiles by remember(task.gid) { mutableStateOf(task.status == "error") }
            AlertDialog(
                onDismissRequest = { confirm = null },
                icon = { Icon(Glyph.Delete, null) },
                title = { Text(if (record) "移除任务记录？" else "取消这个下载？") },
                text = {
                    Column {
                        Text("「${task.name}」", maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(8.dp))
                        if (record) Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .toggleable(value = alsoFiles, role = Role.Checkbox, onValueChange = { alsoFiles = it }),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = alsoFiles, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Text("同时删除手机上的文件")
                        } else Text("已下载的部分会一并删除。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        startOp(DownloadService.REMOVE, task.gid, delete = !record || alsoFiles)
                        if (detailGid == task.gid) detailGid = null
                        confirm = null
                    }) { Text(if (record) "移除" else "取消下载", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text("返回") } },
            )
        }
        pick?.let { (list, saveCopy) ->
            AlertDialog(
                onDismissRequest = { pick = null },
                icon = { Icon(if (saveCopy) Glyph.SaveAlt else Glyph.Open, null) },
                title = { Text(if (saveCopy) "选择要另存的文件" else "选择要打开的文件") },
                text = {
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(list) { file ->
                            ListItem(
                                headlineContent = { Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text(fmt(file.length())) },
                                modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable {
                                    pick = null
                                    if (saveCopy) export(file) else openFile(file)
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            )
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { pick = null }) { Text("取消") } },
            )
        }
    }

    @Composable
    private fun RunningPage(
        items: List<Task>, state: LazyListState, group: Int, onGroup: (Int) -> Unit,
        onOpen: (Task) -> Unit, onAction: (Task) -> Unit, onRemove: (Task) -> Unit,
    ) {
        val groups = listOf<(Task) -> Boolean>(
            { true }, { it.status == "active" || it.status == "waiting" }, { it.status == "paused" }, { it.status == "error" },
        )
        val shown = items.filter(groups[group])
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                PageHeader("轻流", if (items.isEmpty()) "基于 aria2 的轻量下载器" else "共 ${items.size} 个任务", brand = true)
            }
            item(key = "speed") {
                SpeedCard(
                    speedHistory, turtle, "${fmt(turtleKiB * 1024L)}/s",
                    onTurtle = { applyTurtle(!turtle) },
                    onPauseAll = if (items.any { it.status == "active" || it.status == "waiting" }) ({ startOp(DownloadService.PAUSE_ALL) }) else null,
                    onResumeAll = if (items.any { it.status == "paused" && !it.choose }) ({ startOp(DownloadService.RESUME_ALL) }) else null,
                )
            }
            if (items.isNotEmpty()) item(key = "groups") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("全部", "进行中", "已暂停", "失败").forEachIndexed { i, label ->
                        FilterChip(selected = group == i, onClick = { onGroup(i) }, label = { Text("$label ${items.count(groups[i])}") })
                    }
                }
            }
            if (shown.isEmpty()) {
                if (ready) item(key = "empty") {
                    if (items.isEmpty()) EmptyState(Glyph.Download, "还没有下载任务", "点击「新建下载」粘贴链接\n或导入 .torrent 种子文件")
                    else Hint("没有符合条件的任务")
                }
            } else items(shown, key = { it.gid }) { TaskCard(it, onOpen, onAction, onRemove, Modifier.animateItem()) }
        }
    }

    @Composable
    private fun FinishedPage(
        items: List<Task>, state: LazyListState, onClear: () -> Unit,
        onOpen: (Task) -> Unit, onAction: (Task) -> Unit, onRemove: (Task) -> Unit,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header") {
                PageHeader("已完成", if (items.isEmpty()) "完成的下载会出现在这里" else "${items.size} 个任务 · 共 ${fmt(items.sumOf { it.total })}") {
                    if (items.isNotEmpty()) TextButton(onClick = onClear) { Text("清空记录") }
                }
            }
            stats?.let { s -> item(key = "stats") { StatsCard(s) } }
            if (items.isEmpty()) {
                if (ready) item(key = "empty") {
                    EmptyState(Glyph.Done, "还没有完成的下载", "文件保存在「下载/轻流」目录\n完成后点按即可直接打开")
                }
            } else {
                items(items, key = { it.gid }) { FinishedRow(it, onOpen, onAction, onRemove, Modifier.animateItem()) }
                item(key = "tip") {
                    Text(
                        "长按可移除记录，可选择是否同时删除文件",
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    @Composable
    private fun AddSheet(onDismiss: () -> Unit) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val scope = rememberCoroutineScope()
        val links = remember(input) { input.split(Regex("\\s+")).filter { it.isNotEmpty() } }
        val valid = links.filter { link -> listOf("http://", "https://", "magnet:?").any { link.startsWith(it, true) } }
        val invalid = links.size - valid.size
        val hint = when {
            links.isEmpty() -> "点右侧按钮可粘贴剪贴板内容"
            invalid > 0 -> "有 $invalid 个链接无法识别，仅支持 HTTP(S) 或磁力链接"
            valid.size > 1 -> "已识别 ${valid.size} 个链接"
            valid[0].startsWith("magnet:", true) -> "磁力链接 · 将自动附加 Tracker"
            else -> "HTTP(S) 链接 · 最多 8 线程下载"
        }
        ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 28.dp)) {
                Text("新建下载", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "支持 HTTP(S) 和磁力链接，多个链接每行一个",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(20.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { if (it.length <= 64_000) input = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("下载链接") },
                    placeholder = { Text("https://…\nmagnet:?xt=urn:btih:…") },
                    trailingIcon = {
                        if (input.isEmpty()) IconButton(onClick = { input = clipboardText().trim() }) { Icon(Glyph.Paste, "粘贴") }
                        else IconButton(onClick = { input = "" }) { Icon(Glyph.Close, "清空") }
                    },
                    supportingText = { Text(hint) },
                    isError = invalid > 0,
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(16.dp),
                )
                AdvancedOptions(single = valid.size <= 1)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val options = addOptions.toJson(valid.size == 1)
                        valid.forEach { startOp(DownloadService.ADD, it, options = options) }
                        addOptions = addOptions.copy(out = "")
                        askNotifications()
                        scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
                    },
                    enabled = valid.isNotEmpty() && invalid == 0,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Icon(Glyph.Download, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (valid.size > 1) "开始下载 ${valid.size} 个任务" else "开始下载")
                }
                Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    HorizontalDivider(Modifier.weight(1f))
                    Text("或", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider(Modifier.weight(1f))
                }
                OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Icon(Glyph.Folder, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("导入 .torrent 种子文件")
                }
            }
        }
    }

    @Composable
    private fun DetailSheet(task: Task, onDismiss: () -> Unit, onAction: (Task) -> Unit, onRemove: (Task) -> Unit, onSaveCopy: (Task) -> Unit) {
        val c = MaterialTheme.colorScheme
        val tone = statusColor(task.status)
        val failed = task.status == "error"
        val live = !task.finished && !failed
        val info = detail?.takeIf { it.gid == task.gid }
        var page by remember(task.gid) { mutableIntStateOf(if (task.choose) 3 else 0) }
        LaunchedEffect(task.gid) { if (live && !DownloadService.running) startOp(DownloadService.INSPECT) }
        ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 28.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TaskBadge(task, 52.dp)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        SelectionContainer { Text(task.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
                        Spacer(Modifier.height(2.dp))
                        Text(if (task.choose) "等待选择文件" else statusLabel(task.status), style = MaterialTheme.typography.labelLarge, color = tone)
                    }
                }
                if (live) {
                    Spacer(Modifier.height(12.dp))
                    PrimaryTabRow(selectedTabIndex = page, containerColor = Color.Transparent) {
                        listOf("概览", "分片", if (info?.bt == true) "节点" else "连接", "文件").forEachIndexed { i, label ->
                            Tab(selected = page == i, onClick = { page = i }, text = { Text(label) })
                        }
                    }
                }
                if (live && page != 0) {
                    Spacer(Modifier.height(16.dp))
                    if (info == null) Hint("正在读取任务信息…")
                    else when (page) {
                        1 -> PiecesTab(info, task.total)
                        2 -> if (info.bt) PeersTab(info) else ServersTab(info)
                        else -> FilesTab(info, task.choose) { picked ->
                            startOp(DownloadService.SELECT, task.gid, files = picked.sorted().joinToString(","))
                        }
                    }
                } else {
                    if (!task.finished && !failed) {
                        Spacer(Modifier.height(20.dp))
                        TaskProgress(task, tone, 8.dp)
                        Spacer(Modifier.height(8.dp))
                        Row {
                            Text(
                                if (task.total > 0) percent(task.progress) else "正在获取文件信息",
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            )
                            Spacer(Modifier.weight(1f))
                            if (task.status == "active" && task.eta >= 0) Text(
                                "剩余 ${duration(task.eta)}",
                                style = MaterialTheme.typography.labelLarge,
                                color = c.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surfaceContainerHigh).padding(vertical = 4.dp)) {
                        InfoRow(if (task.finished) "大小" else "已下载", if (task.finished) fmt(task.total) else sizeText(task))
                        if (task.status == "active") InfoRow("速度", "${fmt(task.speed)}/s")
                        if (task.paths.size > 1) InfoRow("文件", "${task.paths.size} 个")
                        InfoRow("任务 ID", task.gid)
                        if (task.source.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("来源", Modifier.width(84.dp), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                            Text(task.source, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
                            IconButton(onClick = { copyText(task.source) }) { Icon(Glyph.Copy, "复制链接", Modifier.size(18.dp)) }
                        }
                    }
                    if (failed) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            task.error.ifBlank { "下载失败，原因未知" },
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.errorContainer).padding(16.dp),
                            color = c.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (task.status == "waiting" || task.status == "paused") Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        TextButton(onClick = { startOp(DownloadService.MOVE, task.gid, position = "top") }, modifier = Modifier.weight(1f)) { Text("移至队列最前") }
                        TextButton(onClick = { startOp(DownloadService.MOVE, task.gid, position = "bottom") }, modifier = Modifier.weight(1f)) { Text("移至队列最后") }
                    }
                    Spacer(Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(
                            onClick = { onRemove(task) },
                            modifier = Modifier.weight(1f).height(48.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = c.error),
                        ) {
                            Icon(Glyph.Delete, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (task.finished || failed) "移除记录" else "取消下载")
                        }
                        if (!failed || task.source.isNotEmpty()) Button(onClick = { if (task.choose) page = 3 else onAction(task) }, modifier = Modifier.weight(1f).height(48.dp)) {
                            Icon(actionIcon(task), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(actionLabel(task))
                        }
                    }
                    if (task.finished) TextButton(onClick = { onSaveCopy(task) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Icon(Glyph.SaveAlt, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("另存一份到其他位置")
                    }
                }
            }
        }
    }

    @Composable
    private fun SettingsPage() {
        val dark = isDark(themeMode)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            PageHeader("设置", "外观、Tracker 与关于")
            Section("外观") {
                Column(Modifier.padding(16.dp)) {
                    Text("主题模式", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(12.dp))
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        listOf("跟随系统", "浅色", "深色").forEachIndexed { i, label ->
                            SegmentedButton(
                                selected = themeMode == i,
                                onClick = { themeMode = i; ui.edit().putInt("theme", i).apply() },
                                shape = SegmentedButtonDefaults.itemShape(i, 3),
                                icon = {},
                            ) { Text(label, maxLines = 1) }
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SectionDivider()
                    SwitchRow("动态取色", "使用壁纸颜色作为主题色", dynamicColor) {
                        dynamicColor = it; ui.edit().putBoolean("dynamic", it).apply()
                    }
                }
                SectionDivider()
                SwitchRow("纯黑背景", if (dark) "深色模式下使用纯黑，OLED 屏幕更省电" else "仅在深色模式下生效", pureBlack, enabled = dark) {
                    pureBlack = it; ui.edit().putBoolean("black", it).apply()
                }
            }
            Section("下载") {
                Column(Modifier.padding(16.dp)) {
                    Text("低速模式上限", style = MaterialTheme.typography.bodyLarge)
                    Text("在下载页打开「低速模式」后生效，给其他应用留出带宽", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    val limits = listOf(256, 512, 1024, 2048, 5120)
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        limits.forEachIndexed { i, kib ->
                            SegmentedButton(
                                selected = turtleKiB == kib,
                                onClick = { applyTurtleKiB(kib) },
                                shape = SegmentedButtonDefaults.itemShape(i, limits.size),
                                icon = {},
                            ) { Text(if (kib < 1024) "${kib}K" else "${kib / 1024}M", maxLines = 1) }
                        }
                    }
                }
                SectionDivider()
                SwitchRow("BT 下载前选择文件", "添加种子或磁力链接后先暂停，选好文件再开始", chooseFiles) {
                    chooseFiles = it; Engine.prefs(this@MainActivity).edit().putBoolean("chooseFiles", it).apply()
                }
                SectionDivider()
                SwitchRow("识别剪贴板链接", "回到应用时，如果剪贴板里有新的下载链接会提示", clipWatch) {
                    clipWatch = it; ui.edit().putBoolean("clipboard", it).apply()
                }
            }
            Section("Tracker 订阅") { TrackerSettings() }
            Section("关于") {
                InfoRow("版本", versionName)
                InfoRow("下载引擎", "aria2 1.37.0 · OpenSSL")
                InfoRow("并发", "同时 3 个任务，单任务默认 8 线程")
                InfoRow("保存位置", remember { engine.target().path })
                InfoRow("隐私", "无账号、广告或埋点；RPC 只监听本机回环地址")
            }
        }
    }

    @Composable
    private fun AdvancedOptions(single: Boolean) {
        var open by remember { mutableStateOf(addOptions.custom) }
        TextButton(onClick = { open = !open }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(if (open) "收起高级选项" else if (addOptions.custom) "高级选项（已设置）" else "高级选项")
            Spacer(Modifier.width(4.dp))
            Icon(if (open) Glyph.ExpandLess else Glyph.ExpandMore, null, Modifier.size(18.dp))
        }
        AnimatedVisibility(visible = open) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val field = Modifier.fillMaxWidth()
                val shape = RoundedCornerShape(16.dp)
                OutlinedTextField(
                    addOptions.out, { addOptions = addOptions.copy(out = it) }, field, enabled = single,
                    label = { Text("文件名") }, placeholder = { Text(if (single) "自动" else "多个链接时不可用") }, singleLine = true, shape = shape,
                )
                Column {
                    Text("连接数：${addOptions.split}", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = addOptions.split.toFloat(),
                        onValueChange = { addOptions = addOptions.copy(split = it.roundToInt()) },
                        valueRange = 1f..16f,
                        steps = 14,
                    )
                }
                OutlinedTextField(
                    addOptions.userAgent, { addOptions = addOptions.copy(userAgent = it) }, field,
                    label = { Text("User-Agent") }, placeholder = { Text("默认 aria2/1.37.0") }, singleLine = true, shape = shape,
                )
                OutlinedTextField(addOptions.referer, { addOptions = addOptions.copy(referer = it) }, field, label = { Text("Referer") }, singleLine = true, shape = shape)
                OutlinedTextField(addOptions.cookie, { addOptions = addOptions.copy(cookie = it) }, field, label = { Text("Cookie") }, singleLine = true, shape = shape)
                OutlinedTextField(
                    addOptions.headers, { addOptions = addOptions.copy(headers = it) }, field,
                    label = { Text("额外请求头") }, placeholder = { Text("每行一个，如 Authorization: Bearer …") }, minLines = 2, maxLines = 4, shape = shape,
                )
                OutlinedTextField(
                    addOptions.proxy, { addOptions = addOptions.copy(proxy = it) }, field,
                    label = { Text("代理") }, placeholder = { Text("http://127.0.0.1:7890") }, singleLine = true, shape = shape,
                )
                TextButton(onClick = { addOptions = AddOptions() }, enabled = addOptions.custom) { Text("恢复默认") }
            }
        }
    }

    @Composable
    private fun TrackerSettings() {
        var manualMode by remember { mutableStateOf(trackers.manual().isNotEmpty()) }
        var editing by remember { mutableStateOf(if (manualMode) trackers.manual().replace(',', '\n') else trackers.source()) }
        var revision by remember { mutableIntStateOf(0) }
        val active = remember(revision) { if (trackers.manual().isEmpty()) trackers.source() else "手动列表" }
        var cacheTime by remember { mutableLongStateOf(trackers.lastUpdate()) }
        var updating by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        fun refresh(force: Boolean) {
            updating = true
            scope.launch {
                val ok = withContext(Dispatchers.IO) { trackers.refresh(force) }
                cacheTime = trackers.lastUpdate()
                updating = false
                snack(if (ok) "Tracker 列表已更新" else "刷新失败，已保留该源的旧列表（如有）")
            }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !manualMode,
                    onClick = { manualMode = false; editing = trackers.source() },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("订阅地址") }
                SegmentedButton(
                    selected = manualMode,
                    onClick = { manualMode = true; editing = trackers.manual().replace(',', '\n') },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text("手动列表") }
            }
            OutlinedTextField(
                value = editing,
                onValueChange = { if (it.length <= 20000) editing = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (manualMode) "Tracker 地址（每行一个）" else "HTTPS 列表地址") },
                singleLine = !manualMode,
                minLines = if (manualMode) 4 else 1,
                maxLines = if (manualMode) 8 else 1,
                shape = RoundedCornerShape(16.dp),
            )
            Row {
                Icon(Glyph.Info, null, Modifier.padding(top = 1.dp).size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                val updated = if (cacheTime > 0) DateFormat.getDateTimeInstance().format(Date(cacheTime)) else "尚无远程缓存"
                Text(
                    "正在使用：$active" + if (active != "手动列表") "\n上次更新：$updated" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    enabled = !updating,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val value = editing.trim()
                        if (manualMode) {
                            val list = TrackerList.normalize(value)
                            if (list.isEmpty()) snack("请输入有效的 UDP / HTTP(S) Tracker 地址")
                            else { trackers.setManual(list); revision++; snack("手动列表已保存") }
                        } else if (!TrackerStore.validSource(value)) snack("请输入有效的 HTTPS 列表地址")
                        else { trackers.setSource(value); revision++; cacheTime = trackers.lastUpdate(); refresh(true) }
                    },
                ) { Text("保存") }
                FilledTonalButton(
                    enabled = !updating && active != "手动列表",
                    modifier = Modifier.weight(1f),
                    onClick = { refresh(true) },
                ) {
                    if (updating) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Icon(Glyph.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("立即刷新")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "只作用于新添加的磁力任务；自定义源不可用时不会切回默认源。",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(enabled = !updating, onClick = {
                    manualMode = false
                    editing = TrackerList.DEFAULT_SOURCE
                    trackers.setSource(editing)
                    revision++
                    cacheTime = trackers.lastUpdate()
                    refresh(false)
                }) { Text("恢复默认") }
            }
        }
    }
}

private fun statusIcon(status: String) = when (status) {
    "active" -> Glyph.Download
    "waiting" -> Glyph.Schedule
    "paused" -> Glyph.Pause
    "error" -> Glyph.Error
    else -> Glyph.Done
}

private fun actionIcon(task: Task) = if (task.choose) Glyph.Checklist else when (task.status) {
    "paused" -> Glyph.Play
    "complete" -> Glyph.Open
    "error" -> Glyph.Refresh
    else -> Glyph.Pause
}

private fun actionLabel(task: Task) = if (task.choose) "选择文件" else when (task.status) {
    "paused" -> "继续"
    "complete" -> "打开"
    "error" -> "重试"
    else -> "暂停"
}

@Composable
private fun statusColor(status: String): Color {
    val c = MaterialTheme.colorScheme
    return when (status) {
        "waiting" -> c.tertiary
        "paused" -> c.outline
        "error" -> c.error
        else -> c.primary
    }
}

@Composable
private fun PageHeader(title: String, subtitle: String, brand: Boolean = false, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (brand) {
            val c = MaterialTheme.colorScheme
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(Brush.linearGradient(listOf(c.primary, c.tertiary))),
                contentAlignment = Alignment.Center,
            ) { Icon(Glyph.ArrowDown, null, Modifier.size(26.dp), tint = c.onPrimary) }
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action()
    }
}

@Composable
private fun SpeedCard(
    history: List<Long>, turtle: Boolean, limit: String,
    onTurtle: () -> Unit, onPauseAll: (() -> Unit)?, onResumeAll: (() -> Unit)?,
) {
    val c = MaterialTheme.colorScheme
    val parts = fmt(history.lastOrNull() ?: 0L).split(' ')
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(Brush.linearGradient(listOf(c.primaryContainer, c.secondaryContainer)))
            .padding(start = 22.dp, top = 20.dp, end = 22.dp, bottom = 18.dp),
    ) {
        Text("实时速度", style = MaterialTheme.typography.labelLarge, color = c.onPrimaryContainer.copy(alpha = .72f))
        Row {
            Text(
                parts[0],
                Modifier.alignByBaseline(),
                color = c.onPrimaryContainer,
                style = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "${parts.getOrElse(1) { "B" }}/s",
                Modifier.alignByBaseline(),
                color = c.onPrimaryContainer.copy(alpha = .8f),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        Spacer(Modifier.height(10.dp))
        Sparkline(history, c.primary, Modifier.fillMaxWidth().height(56.dp))
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(CircleShape).background(if (turtle) c.primary else c.onPrimaryContainer.copy(alpha = .08f))
                    .clickable(onClickLabel = "切换低速模式", onClick = onTurtle).padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val tint = if (turtle) c.onPrimary else c.onPrimaryContainer
                Icon(Glyph.Speed, null, Modifier.size(16.dp), tint = tint)
                Spacer(Modifier.width(6.dp))
                Text(if (turtle) "低速 $limit" else "低速模式", color = tint, style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.weight(1f))
            CardIcon(Glyph.Pause, "全部暂停", onPauseAll)
            CardIcon(Glyph.Play, "全部继续", onResumeAll)
        }
    }
}

@Composable
private fun CardIcon(icon: ImageVector, label: String, onClick: (() -> Unit)?) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier.size(36.dp).clip(CircleShape).background(c.onPrimaryContainer.copy(alpha = .08f))
            .clickable(enabled = onClick != null, onClickLabel = label) { onClick?.invoke() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(18.dp), tint = c.onPrimaryContainer.copy(alpha = if (onClick != null) 1f else .38f)) }
}

/** Last 60 seconds of total speed, newest on the right. */
@Composable
private fun Sparkline(values: List<Long>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val slots = 60
        val stroke = 2.5.dp.toPx()
        val shown = values.takeLast(slots)
        if (shown.size < 2) {
            val y = size.height - stroke / 2
            drawLine(color.copy(alpha = .35f), Offset(0f, y), Offset(size.width, y), stroke, StrokeCap.Round)
            return@Canvas
        }
        val step = size.width / (slots - 1)
        val start = slots - shown.size
        val peak = shown.max().coerceAtLeast(1L).toFloat()
        val line = Path()
        var px = 0f
        var py = 0f
        shown.forEachIndexed { i, v ->
            val x = (start + i) * step
            val y = stroke / 2 + (size.height - stroke) * (1f - v / peak)
            if (i == 0) line.moveTo(x, y) else line.cubicTo((px + x) / 2, py, (px + x) / 2, y, x, y)
            px = x
            py = y
        }
        val area = Path().apply {
            addPath(line)
            lineTo(size.width, size.height)
            lineTo(start * step, size.height)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = .28f), Color.Transparent)))
        drawPath(line, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun TaskBadge(task: Task, size: Dp = 44.dp) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(size * 0.32f)
    if (task.finished) {
        val ext = if (task.paths.size > 1) "BT" else extension(task.name)
        val (bg, fg) = when (ext) {
            in MEDIA -> c.tertiaryContainer to c.onTertiaryContainer
            in ARCHIVE -> c.secondaryContainer to c.onSecondaryContainer
            else -> c.primaryContainer to c.onPrimaryContainer
        }
        Box(Modifier.size(size).clip(shape).background(bg), contentAlignment = Alignment.Center) {
            if (ext.isEmpty()) Icon(Glyph.Check, null, Modifier.size(size / 2), tint = fg)
            else Text(ext, color = fg, fontWeight = FontWeight.Bold, fontSize = if (ext.length > 3) 10.sp else 12.sp, maxLines = 1)
        }
    } else {
        val tone = statusColor(task.status)
        Box(Modifier.size(size).clip(shape).background(tone.copy(alpha = .14f)), contentAlignment = Alignment.Center) {
            Icon(statusIcon(task.status), null, Modifier.size(size / 2), tint = tone)
        }
    }
}

@Composable
private fun TaskProgress(task: Task, tone: Color, height: Dp = 6.dp) {
    val modifier = Modifier.fillMaxWidth().height(height)
    if (task.status == "active" && task.total == 0L) {
        LinearProgressIndicator(modifier = modifier, color = tone, trackColor = tone.copy(alpha = .16f), strokeCap = StrokeCap.Round)
    } else {
        val value by animateFloatAsState(task.progress, label = "progress")
        LinearProgressIndicator(progress = { value }, modifier = modifier, color = tone, trackColor = tone.copy(alpha = .16f), strokeCap = StrokeCap.Round)
    }
}

@Composable
private fun TaskCard(task: Task, onOpen: (Task) -> Unit, onAction: (Task) -> Unit, onRemove: (Task) -> Unit, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val tone = statusColor(task.status)
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surfaceContainerLow)
            .combinedClickable(onClick = { onOpen(task) }, onLongClick = { onRemove(task) })
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TaskBadge(task)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(task.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(3.dp))
                Text(
                    when {
                        task.choose -> "等待选择文件"
                        task.status == "active" -> "下载中 · ${fmt(task.speed)}/s"
                        else -> statusLabel(task.status)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = tone,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(8.dp))
            FilledTonalIconButton(onClick = { onAction(task) }) { Icon(actionIcon(task), actionLabel(task)) }
        }
        if (task.status == "error") {
            Spacer(Modifier.height(10.dp))
            Text(
                task.error.ifBlank { "下载失败，点按查看详情" },
                style = MaterialTheme.typography.bodySmall,
                color = c.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Spacer(Modifier.height(14.dp))
            TaskProgress(task, tone)
            Spacer(Modifier.height(8.dp))
            Row {
                Text(
                    (if (task.total > 0) percent(task.progress) + " · " else "") + sizeText(task),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = c.onSurfaceVariant,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                if (task.status == "active" && task.eta >= 0) Text(
                    "剩余 ${duration(task.eta)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun FinishedRow(task: Task, onOpen: (Task) -> Unit, onAction: (Task) -> Unit, onRemove: (Task) -> Unit, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surfaceContainerLow)
            .combinedClickable(onClick = { onOpen(task) }, onLongClick = { onRemove(task) })
            .padding(start = 14.dp, top = 12.dp, end = 6.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TaskBadge(task)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(task.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                fmt(task.total) + if (task.paths.size > 1) " · ${task.paths.size} 个文件" else "",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
            )
        }
        IconButton(onClick = { onAction(task) }) { Icon(Glyph.Open, "打开", tint = c.primary) }
    }
}

@Composable
private fun EmptyState(icon: ImageVector, title: String, hint: String) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(96.dp).clip(CircleShape).background(c.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(44.dp), tint = c.primary)
        }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(hint, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(
            title,
            Modifier.padding(start = 8.dp, bottom = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow), content = content)
    }
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
}

@Composable
private fun SwitchRow(title: String, summary: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) c.onSurface else c.onSurface.copy(alpha = .38f))
            Text(summary, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(label, Modifier.width(84.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
    }
}

private fun linksIn(text: String) =
    text.split(Regex("\\s+")).filter { link -> listOf("http://", "https://", "magnet:?").any { link.startsWith(it, true) } }
