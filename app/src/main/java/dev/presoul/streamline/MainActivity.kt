package dev.presoul.streamline

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var transferData by mutableStateOf("[]")
    private var showInput by mutableStateOf(false)
    private var input by mutableStateOf("")
    private var uiStarted by mutableStateOf(false)
    private var exporting: String? = null
    private lateinit var trackers: TrackerStore
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { startOp(DownloadService.TORRENT, uri = it); askNotifications() }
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
            withContext(Dispatchers.Main) { toast(if (done) "文件已导出" else "导出失败，请检查空间或目标位置") }
        }
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        exporting = state?.getString("exporting")
        trackers = TrackerStore(this)
        TrackerWorker.schedule(this)
        io.launch { trackers.refresh(false) }
        if (state == null) accept(intent)
        setContent {
            val preferences = getSharedPreferences("ui",0)
            var dynamic by remember { mutableStateOf(preferences.getBoolean("dynamic",false)) }
            var black by remember { mutableStateOf(preferences.getBoolean("black",false)) }
            val colors = if (dynamic && Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(this)
                else darkColorScheme(primary=Color(0xff58e2c1),onPrimary=Color(0xff092c25),
                    background=Color(0xff101820),surface=Color(0xff15202a),surfaceVariant=Color(0xff1b2933),
                    onSurface=Color(0xffedf8fa),onSurfaceVariant=Color(0xffa8bcc2))
            MaterialTheme(colorScheme=if(black)colors.copy(background=Color.Black,surface=Color.Black) else colors) {
                LaunchedEffect(uiStarted) {
                    if (!uiStarted) return@LaunchedEffect
                    var lastNotice=0L
                    while (true) {
                        transferData=DownloadService.snapshot
                        if(lastNotice!=DownloadService.noticeId){
                            lastNotice=DownloadService.noticeId
                            if(lastNotice!=0L)toast(DownloadService.notice)
                        }
                        delay(1000)
                    }
                }
                Home(dynamic,black,{ dynamic=it; preferences.edit().putBoolean("dynamic",it).apply() },
                    { black=it; preferences.edit().putBoolean("black",it).apply() })
            }
        }
    }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState);outState.putString("exporting",exporting) }
    override fun onStart() { super.onStart(); uiStarted=true;DownloadService.uiVisible=true; if(!DownloadService.running)startOp(DownloadService.INSPECT) }
    override fun onStop() { uiStarted=false;DownloadService.uiVisible=false;super.onStop() }
    override fun onDestroy() { io.cancel();super.onDestroy() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent);setIntent(intent);accept(intent) }
    private fun accept(i: Intent?) {
        val value=when(i?.action){Intent.ACTION_VIEW->i.dataString;Intent.ACTION_SEND->i.getStringExtra(Intent.EXTRA_TEXT);else->null}
        if (!value.isNullOrBlank()) { input=value.trim();showInput=true }
    }
    private fun startOp(op:String,value:String?=null,uri:Uri?=null) {
        val i=Intent(this,DownloadService::class.java).setAction(op)
        value?.let { i.putExtra("value",it) }
        uri?.let { i.setData(it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        try { startForegroundService(i) } catch(_:RuntimeException){toast("暂时无法启动下载服务")}
    }
    private fun askNotifications(){
        val p=getPreferences(0)
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED && !p.getBoolean("asked",false)){
            p.edit().putBoolean("asked",true).apply()
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    private fun toast(s:String){ if(s.isNotBlank())Toast.makeText(this,s,Toast.LENGTH_LONG).show() }
    private fun paths(task:JSONObject):List<File>{
        val source=task.optJSONArray("paths")?:return emptyList()
        return runCatching {
            val prefix=Engine(this).downloads.canonicalPath+File.separator
            (0 until source.length()).map { File(source.getString(it)).canonicalFile }.filter{it.path.startsWith(prefix)&&it.isFile}
        }.getOrDefault(emptyList())
    }
    private fun export(file:File){ exporting=file.path;exporter.launch(file.name) }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable private fun Home(dynamic:Boolean,black:Boolean,onDynamic:(Boolean)->Unit,onBlack:(Boolean)->Unit){
        var tab by remember { mutableIntStateOf(0) }
        var detail by remember { mutableStateOf<JSONObject?>(null) }
        var confirm by remember { mutableStateOf<JSONObject?>(null) }
        var exportList by remember { mutableStateOf<List<File>>(emptyList()) }
        val tasks=remember(transferData){
            runCatching{val a=JSONArray(transferData);(0 until a.length()).map{a.getJSONObject(it)}}.getOrDefault(emptyList())
        }
        val complete=tasks.count{it.optString("status")=="complete"}
        val speed=tasks.sumOf{it.optLong("speed")}
        val downloadCount=tasks.count{it.optString("status") in listOf("active","waiting")}
        Scaffold(containerColor=MaterialTheme.colorScheme.background,bottomBar={
            NavigationBar {
                listOf("任务","已完成","设置").forEachIndexed { index,title ->
                    NavigationBarItem(selected=tab==index,onClick={tab=index},icon={Text(listOf("↓","✓","⚙")[index],fontSize=21.sp)},label={Text(title)})
                }
            }
        }) { insets ->
            Column(Modifier.fillMaxSize().padding(insets).padding(horizontal=20.dp)) {
                Spacer(Modifier.height(15.dp))
                Text("Q I N G L I U   /   D O W N L O A D S",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
                Text(if(tab==2)"设置" else "轻流下载",style=MaterialTheme.typography.displaySmall,fontWeight=FontWeight.Bold)
                Text(if(tab==2)"Tracker 与外观" else "$downloadCount 个下载中  ·  $complete 个完成"+if(speed>0)"  ·  ↓ ${DownloadService.size(speed)}/s" else "",
                    style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(18.dp))
                if(tab==2) TrackerSettings(dynamic,black,onDynamic,onBlack)
                else {
                    if(tab==0) {
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            Button(onClick={input="";showInput=true},modifier=Modifier.weight(1f)){Text("＋  添加链接")}
                            FilledTonalButton(onClick={picker.launch(arrayOf("*/*"))}){Text("导入种子")}
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    val shown=tasks.filter{(it.optString("status")=="complete")== (tab==1)}
                    if(shown.isEmpty()) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                        Text(if(tab==0)"暂无任务，可以添加链接或种子" else "完成的下载会出现在这里",color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else LazyColumn(verticalArrangement=Arrangement.spacedBy(9.dp),contentPadding=PaddingValues(bottom=16.dp)){
                        items(shown,key={it.optString("gid")}){ task ->
                            TaskCard(task,{detail=task},{confirm=task}){
                                when(task.optString("status")){
                                    "complete" -> { val found=paths(task); when(found.size){0->toast("文件已不存在");1->export(found.first());else->exportList=found} }
                                    "error"->detail=task
                                    "paused"->startOp(DownloadService.RESUME,task.optString("gid"))
                                    else->startOp(DownloadService.PAUSE,task.optString("gid"))
                                }
                            }
                        }
                    }
                }
            }
        }
        if(showInput) AlertDialog(onDismissRequest={showInput=false},title={Text("添加链接")},text={
            OutlinedTextField(input,{input=it},placeholder={Text("https://… 或 magnet:…")},singleLine=true)
        },confirmButton={
            TextButton(onClick={
                val value=input.trim()
                if(listOf("http://","https://","magnet:?").none{value.startsWith(it,true)})toast("仅支持 HTTP(S) 或磁力链接")
                else {showInput=false;startOp(DownloadService.ADD,value);askNotifications()}
            }){Text("开始下载")}
        },dismissButton={TextButton(onClick={showInput=false}){Text("取消")}})
        detail?.let { task ->
            AlertDialog(onDismissRequest={detail=null},title={Text(task.optString("name"))},
                text={Text(task.optString("error").ifBlank { "${DownloadService.size(task.optLong("done"))} / ${DownloadService.size(task.optLong("total"))}" })},
                confirmButton={TextButton(onClick={detail=null}){Text("关闭")}})
        }
        confirm?.let { task ->
            AlertDialog(onDismissRequest={confirm=null},title={Text(if(task.optString("status") in listOf("complete","error"))"移除任务记录？" else "取消下载？")},
                text={Text("这不会删除手机上的文件。")},dismissButton={TextButton(onClick={confirm=null}){Text("返回")}},
                confirmButton={TextButton(onClick={startOp(DownloadService.REMOVE,task.optString("gid"));confirm=null}){Text("确认")}})
        }
        if(exportList.isNotEmpty())AlertDialog(onDismissRequest={exportList=emptyList()},title={Text("选择要导出的文件")},
            text={LazyColumn(Modifier.heightIn(max=360.dp)){items(exportList){file->TextButton(onClick={exportList=emptyList();export(file)}){Text(file.name)}}}},
            confirmButton={TextButton(onClick={exportList=emptyList()}){Text("取消")}})
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable private fun TaskCard(task:JSONObject,detail:()->Unit,remove:()->Unit,action:()->Unit){
        val done=task.optLong("done");val total=task.optLong("total");val status=task.optString("status")
        val state=when(status){"active"->"下载中 · ${DownloadService.size(task.optLong("speed"))}/s";"waiting"->"排队中";"paused"->"已暂停";"complete"->"已完成";"error"->"失败";else->status}
        Card(Modifier.fillMaxWidth().combinedClickable(onClick=detail,onLongClick=remove),shape=RoundedCornerShape(18.dp),
              colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceVariant)){
            Column(Modifier.padding(horizontal=14.dp,vertical=10.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)) {
                        Text(task.optString("name"),fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text("$state  ·  ${DownloadService.size(done)}"+if(total>done)" / ${DownloadService.size(total)}" else "",
                            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick=action){Text(when(status){"paused"->"继续";"complete"->"导出";"error"->"详情";else->"暂停"})}
                }
                if(status!="error") LinearProgressIndicator(progress={if(status=="complete")1f else if(total>0)(done.toDouble()/total).coerceIn(0.0,1.0).toFloat() else 0f},modifier=Modifier.fillMaxWidth())
            }
        }
    }

    @Composable private fun TrackerSettings(dynamic:Boolean,black:Boolean,onDynamic:(Boolean)->Unit,onBlack:(Boolean)->Unit){
        var manualMode by remember { mutableStateOf(trackers.manual().isNotEmpty()) }
        var editing by remember { mutableStateOf(if(manualMode)trackers.manual().replace(',', '\n') else trackers.source()) }
        var revision by remember { mutableIntStateOf(0) }
        val activeDescription=remember(revision){if(trackers.manual().isEmpty())trackers.source() else "手动列表"}
        var cacheTime by remember { mutableLongStateOf(trackers.lastUpdate()) }
        var updating by remember { mutableStateOf(false) }
        val scope=rememberCoroutineScope()
        fun refresh(force:Boolean) {
            updating=true
            scope.launch {
                val ok=withContext(Dispatchers.IO){trackers.refresh(force)}
                cacheTime=trackers.lastUpdate();updating=false
                toast(if(ok)"Tracker 列表已更新" else "刷新失败；保留该源的旧列表（如有）")
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("Tracker 订阅",style=MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(selected=!manualMode,onClick={manualMode=false;editing=trackers.source()},label={Text("订阅地址")})
                FilterChip(selected=manualMode,onClick={manualMode=true;editing=trackers.manual().replace(',', '\n')},label={Text("手动列表")})
            }
            OutlinedTextField(editing,{if(it.length<=20000)editing=it},label={Text(if(manualMode)"Tracker 地址（每行一个）" else "HTTPS Tracker 列表地址")},
                singleLine=!manualMode,minLines=if(manualMode)3 else 1,maxLines=if(manualMode)5 else 1,modifier=Modifier.fillMaxWidth())
            Text("当前：$activeDescription"+if(trackers.manual().isEmpty())"\n上次成功：${if(cacheTime>0) DateFormat.getDateTimeInstance().format(Date(cacheTime)) else "尚无远程缓存"}" else "",
                color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Button(enabled=!updating,onClick={
                    val value=editing.trim()
                    if(manualMode){
                        val list=TrackerList.normalize(value)
                        if(list.isEmpty())toast("请输入有效的 UDP / HTTP(S) tracker 地址")
                        else {trackers.setManual(list);revision++;toast("手动列表已保存")}
                    } else if(!TrackerStore.validSource(value))toast("请输入有效的 HTTPS 列表地址")
                    else {trackers.setSource(value);revision++;cacheTime=trackers.lastUpdate();refresh(true)}
                }){Text("保存")}
                OutlinedButton(enabled=!updating && activeDescription!="手动列表",onClick={refresh(true)}){Text("刷新")}
                TextButton(enabled=!updating,onClick={
                    manualMode=false;editing=TrackerList.DEFAULT_SOURCE;trackers.setSource(editing);revision++;cacheTime=trackers.lastUpdate();refresh(false)
                }){Text("恢复默认")}
            }
            Text("只用于新添加的磁力任务。自定义源不可用时，不会切回默认源。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
            if(Build.VERSION.SDK_INT>=31) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                Text("壁纸动态取色");Switch(dynamic,onDynamic)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                Text("纯黑背景");Switch(black,onBlack)
            }
        }
    }
}
