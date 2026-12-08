package dev.presoul.streamline;

import android.app.*;
import android.content.*;
import android.os.*;
import android.net.Uri;
import android.util.AtomicFile;
import android.util.Base64;
import org.json.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public final class DownloadService extends Service {
    static final String INSPECT="inspect", ADD="add", TORRENT="torrent", PAUSE="pause", RESUME="resume", REMOVE="remove", RETRY="retry",
        PAUSE_ALL="pauseAll", RESUME_ALL="resumeAll", CLEAR="clear", SPEED="speed", MOVE="move", SELECT="select";
    static volatile String snapshot="[]", notice="", detail="";
    /** gid whose pieces, peers and files the UI shows; null when none. */
    static volatile String focus;
    static volatile long noticeId;
    static volatile boolean running, uiVisible;
    private static final ScheduledThreadPoolExecutor WORKER = new ScheduledThreadPoolExecutor(1);
    private static final int NOTIFICATION=214;
    private static final String CHANNEL="transfers", RESULT="results";
    private static final String[] KEYS={"gid","status","totalLength","completedLength","downloadSpeed","uploadSpeed","files","bittorrent","errorMessage","followedBy","following","infoHash","dir"};
    private static final String[] DETAIL={"gid","status","bitfield","numPieces","pieceLength","connections","numSeeders","uploadSpeed","uploadLength","files","bittorrent","dir"};
    /** Per-task aria2 options the add sheet may set. */
    private static final Set<String> OPTIONS=new HashSet<>(Arrays.asList("out","split","max-connection-per-server","user-agent","referer","header","all-proxy"));
    private final Handler main=new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String,JSONObject> history=new LinkedHashMap<>();
    private final HashMap<String,Long> lastDone=new HashMap<>();
    /** BitTorrent tasks paused until the user picks files, and magnet metadata tasks that will produce them. */
    private Set<String> choosing, metadata;
    private Engine engine;
    private AtomicFile historyFile;
    private ScheduledFuture<?> poll;
    private volatile boolean disposed;
    private volatile int lastStart;
    private long idleSince, lastPoll, lastTick;
    private String lastHistory="";
    private String lastNotification="";
    private boolean initialized;
    @Override public void onCreate() {
        super.onCreate();
        running=true;
        engine = new Engine(this);
        historyFile = history(this);
        SharedPreferences p=Engine.prefs(this);
        choosing=new HashSet<>(p.getStringSet("choosing",Collections.emptySet()));
        metadata=new HashSet<>(p.getStringSet("metadata",Collections.emptySet()));
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"下载任务",NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(RESULT,"下载完成提醒",NotificationManager.IMPORTANCE_DEFAULT));
    }
    private static AtomicFile history(Context c) { return new AtomicFile(new File(c.getFilesDir(),"completed.json")); }
    /** Loads finished-task history for the UI while the service (and aria2) is not running. */
    static void preload(Context c) {
        if (running) return;
        try {
            JSONArray cached=new JSONArray(new String(history(c).readFully(),StandardCharsets.UTF_8)), shown=new JSONArray();
            for(int j=cached.length()-1;j>=0;j--) shown.put(cached.get(j));
            if (!running) snapshot=shown.toString();
        } catch (Exception ignored) {}
    }
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public int onStartCommand(Intent i,int flags,int id) {
        lastStart=id;
        try { startForeground(NOTIFICATION, notification("正在准备…",-2)); }
        catch (RuntimeException e) { problem("Android 暂时不允许启动后台下载"); stopSelf(id); return START_NOT_STICKY; }
        final String op=i==null?INSPECT:i.getAction();
        final String value=i==null?null:i.getStringExtra("value");
        final boolean delete=i!=null && i.getBooleanExtra("delete",false);
        final String options=i==null?null:i.getStringExtra("options");
        final String files=i==null?null:i.getStringExtra("files");
        final String position=i==null?null:i.getStringExtra("position");
        final Uri uri=i==null?null:i.getData();
        WORKER.execute(() -> {
            if (disposed) return;
            idleSince=0;lastNotification="";
            try {
                if (!initialized) {
                    try {
                        JSONArray cached = new JSONArray(new String(historyFile.readFully(),StandardCharsets.UTF_8));
                        for(int j=0;j<cached.length();j++){JSONObject o=cached.getJSONObject(j);history.put(o.getString("gid"),o);}
                    } catch (Exception ignored) {}
                    initialized=true;
                }
                if (REMOVE.equals(op) && history.containsKey(value)) {
                    JSONObject record=history.remove(value);
                    persist();
                    if (engine.alive()) try { engine.rpc("aria2.removeDownloadResult",value); } catch (Exception ignored) {}
                    if (delete) deleteFiles(record.optJSONArray("paths"));
                } else if (CLEAR.equals(op)) {
                    history.clear();
                    persist();
                    if (engine.alive()) try { engine.rpc("aria2.purgeDownloadResult"); } catch (Exception ignored) {}
                } else if (SPEED.equals(op) && !engine.alive()) {
                    // Nothing running: the limit is read from preferences when aria2 next starts.
                } else {
                    engine.start();
                    switch (op==null?INSPECT:op) {
                        case ADD: {
                            if (value==null || value.length()>16000) throw new IOException("链接无效");
                            URI link = URI.create(value);
                            String scheme=String.valueOf(link.getScheme()).toLowerCase(Locale.ROOT);
                            boolean magnet="magnet".equals(scheme);
                            JSONObject opts = new JSONObject().put("dir",engine.target().getAbsolutePath());
                            merge(opts,options);
                            if (magnet) {
                                String trackers=new TrackerStore(this).effective();
                                if (!trackers.isEmpty()) opts.put("bt-tracker",trackers);
                                // The real download starts paused once metadata arrives, so the user can pick files.
                                if (chooseFiles()) opts.put("pause-metadata","true");
                            } else if (!("http".equals(scheme)||"https".equals(scheme)) || link.getHost()==null) {
                                throw new IOException("仅支持 HTTP、HTTPS 或磁力链接");
                            }
                            String gid=String.valueOf(engine.rpc("aria2.addUri",new JSONArray().put(value),opts));
                            if (opts.has("pause-metadata")) { metadata.add(gid); saveSets(); }
                            break;
                        }
                        case TORRENT: {
                            if (uri==null || !"content".equals(uri.getScheme())) throw new IOException("请选择种子文件");
                            JSONObject opts=new JSONObject().put("dir",engine.target().getAbsolutePath());
                            merge(opts,options);
                            opts.remove("out");
                            boolean choose=chooseFiles();
                            if (choose) opts.put("pause","true");
                            String gid;
                            try (InputStream in=getContentResolver().openInputStream(uri)) {
                                gid=String.valueOf(engine.rpc("aria2.addTorrent",Base64.encodeToString(Engine.read(in,2*1024*1024),Base64.NO_WRAP),new JSONArray(),opts));
                            }
                            if (choose) { choosing.add(gid); saveSets(); }
                            break;
                        }
                        case PAUSE: engine.rpc("aria2.forcePause",value); break;
                        case RESUME:
                            engine.rpc("aria2.unpause",value);
                            if (choosing.remove(value)) saveSets();
                            break;
                        case PAUSE_ALL: engine.rpc("aria2.forcePauseAll"); break;
                        case RESUME_ALL: {
                            // Leave tasks that still wait for a file choice paused.
                            JSONArray waiting=(JSONArray)engine.rpc("aria2.tellWaiting",0,1000,new JSONArray().put("gid").put("status"));
                            for (int j=0;j<waiting.length();j++) {
                                JSONObject o=waiting.getJSONObject(j);
                                if ("paused".equals(o.optString("status")) && !choosing.contains(o.optString("gid"))) engine.rpc("aria2.unpause",o.optString("gid"));
                            }
                            break;
                        }
                        case SPEED:
                            engine.rpc("aria2.changeGlobalOption",new JSONObject().put("max-overall-download-limit",Engine.limit(this)));
                            break;
                        case MOVE: engine.rpc("aria2.changePosition",value,0,"top".equals(position)?"POS_SET":"POS_END"); break;
                        case SELECT: {
                            if (files==null || files.isEmpty()) throw new IOException("请至少选择一个文件");
                            String status=((JSONObject)engine.rpc("aria2.tellStatus",value,new JSONArray().put("status"))).optString("status");
                            boolean wasRunning=!"paused".equals(status), chose=choosing.remove(value);
                            // aria2 only changes the file selection of paused or waiting downloads.
                            if (wasRunning) { engine.rpc("aria2.forcePause",value); awaitStatus(value,"active","waiting"); }
                            engine.rpc("aria2.changeOption",value,new JSONObject().put("select-file",files));
                            if (chose) saveSets();
                            if (chose || wasRunning) engine.rpc("aria2.unpause",value);
                            break;
                        }
                        case RETRY: {
                            JSONObject old=history.get(value);
                            String source=old==null?"":old.optString("source"), dir=old==null?"":old.optString("dir");
                            if (source.isEmpty()) throw new IOException("缺少原始链接，无法重试");
                            // Same folder lets aria2 continue from the partial file and its .aria2 control file.
                            JSONObject again=new JSONObject().put("dir",!dir.isEmpty() && engine.rootOf(new File(dir,"x"))!=null?dir:engine.target().getAbsolutePath());
                            if (source.startsWith("magnet:")) {
                                String trackers=new TrackerStore(this).effective();
                                if (!trackers.isEmpty()) again.put("bt-tracker",trackers);
                            }
                            engine.rpc("aria2.addUri",new JSONArray().put(source),again);
                            history.remove(value);
                            persist();
                            break;
                        }
                        case REMOVE: {
                            JSONObject status=(JSONObject)engine.rpc("aria2.tellStatus",value,new JSONArray().put("files"));
                            engine.rpc("aria2.forceRemove",value);
                            if (choosing.remove(value)) saveSets();
                            if (delete) { awaitStatus(value,"active","waiting","paused"); deleteFiles(paths(status.optJSONArray("files"),false)); }
                            try { engine.rpc("aria2.removeDownloadResult",value); } catch (Exception ignored) {}
                            break;
                        }
                    }
                    if (!INSPECT.equals(op)) engine.rpc("aria2.saveSession");
                }
                refresh();
            } catch (Exception e) {
                String m=e.getMessage();
                problem(m==null?"下载操作失败":m.replaceAll("(?i)(?:https?|magnet):\\S+","[链接]"));
                if (!engine.alive()) stopIfCurrent(id);
            }
            if (!disposed && (poll==null || poll.isCancelled())) {
                poll=WORKER.scheduleWithFixedDelay(() -> {
                    if (disposed) return;
                    long now=SystemClock.elapsedRealtime();
                    if (!uiVisible && now-lastPoll<12000) return;
                    lastPoll=now;
                    try { refresh(); }
                    catch (Exception e) { problem("下载引擎已停止，打开应用后可恢复任务"); stopIfCurrent(lastStart); }
                },1,1,TimeUnit.SECONDS);
            }
        });
        return START_NOT_STICKY;
    }
    private boolean chooseFiles() { return Engine.prefs(this).getBoolean("chooseFiles",true); }
    private void saveSets() {
        Engine.prefs(this).edit().putStringSet("choosing",new HashSet<>(choosing)).putStringSet("metadata",new HashSet<>(metadata)).apply();
    }
    private static void merge(JSONObject opts,String options) throws JSONException {
        if (options==null || options.isEmpty()) return;
        JSONObject extra=new JSONObject(options);
        for (Iterator<String> k=extra.keys();k.hasNext();) {
            String key=k.next();
            if (OPTIONS.contains(key)) opts.put(key,extra.get(key));
        }
    }
    private void stopIfCurrent(int id) { main.post(() -> {if (!disposed && lastStart==id) stopSelf(id);}); }
    private void refresh() throws Exception {
        if (!engine.alive()) {
            // Only history was touched (or aria2 exited): nothing to keep the foreground service for.
            snapshot=shown(new JSONArray()).toString();
            detail="";
            stopIfCurrent(lastStart);
            return;
        }
        JSONArray fields=new JSONArray(Arrays.asList(KEYS));
        JSONArray active=(JSONArray)engine.rpc("aria2.tellActive",fields);
        JSONArray waiting=(JSONArray)engine.rpc("aria2.tellWaiting",0,300,fields);
        JSONArray stopped=(JSONArray)engine.rpc("aria2.tellStopped",0,150,fields);
        JSONArray display=new JSONArray();
        HashSet<String> seen=new HashSet<>();
        int current=active.length(), completed=0; long speed=0, done=0, total=0, bytes=0;
        for (JSONArray list : new JSONArray[]{active,waiting}) for(int j=0;j<list.length();j++){
            JSONObject o=list.getJSONObject(j);
            String status=o.optString("status"), gid=o.getString("gid");
            if (status.equals("waiting")) current++;
            if (status.equals("active") && o.optLong("totalLength")>0) { total+=o.optLong("totalLength"); done+=o.optLong("completedLength"); }
            speed+=o.optLong("downloadSpeed");
            long have=o.optLong("completedLength");
            Long before=lastDone.put(gid,have);
            if (before!=null && have>before) bytes+=have-before;
            seen.add(gid);
            display.put(record(o));
        }
        for(int j=stopped.length()-1;j>=0;j--){
            JSONObject o=stopped.getJSONObject(j);
            String status=o.optString("status"), gid=o.getString("gid");
            JSONArray next=o.optJSONArray("followedBy");
            if (next!=null) {
                // Magnet metadata arrived; its follow-up download waits paused for a file choice.
                if (metadata.remove(gid)) {
                    for (int k=0;k<next.length();k++) choosing.add(next.optString(k));
                    saveSets();
                    if (uiVisible) problem("种子信息已获取，请选择要下载的文件");
                    else tell("请选择要下载的文件","种子信息已获取，打开应用选择文件",android.R.drawable.stat_sys_download_done,gid);
                }
                try { engine.rpc("aria2.removeDownloadResult",gid); } catch (Exception ignored) {}
            } else if (status.equals("complete")||status.equals("error")) {
                if (metadata.remove(gid) | choosing.remove(gid)) saveSets();
                boolean fresh=!history.containsKey(gid);
                JSONObject record=record(o);
                history.put(gid,record);
                Long before=lastDone.remove(gid);
                long have=o.optLong("completedLength");
                if (before!=null && have>before) bytes+=have-before;
                if (fresh) {
                    announce(record);
                    if (status.equals("complete")) completed++;
                }
                // History owns finished tasks now; otherwise aria2 saves failed ones in its session and retries them on every start.
                try { engine.rpc("aria2.removeDownloadResult",gid); } catch (Exception ignored) {}
            }
        }
        lastDone.keySet().retainAll(seen);
        while(history.size()>150) history.remove(history.keySet().iterator().next());
        persist();
        snapshot=shown(display).toString();
        String watched=focus;
        detail=watched==null?"":describe(watched);
        long now=SystemClock.elapsedRealtime();
        long gap=lastTick==0?0:Math.min(now-lastTick,15000);
        lastTick=now;
        Stats.add(this,bytes,speed,active.length()>0?gap:0,completed);
        String text=current>0?current+" 个任务 · "+size(speed)+"/s":"等待任务";
        int percent=current==0?-2:total>0?(int)(done*100/total):-1;
        if(!(text+percent).equals(lastNotification)){
            lastNotification=text+percent;
            getSystemService(NotificationManager.class).notify(NOTIFICATION,notification(text,percent));
        }
        // Stay up while downloading, or while the open details sheet needs live data.
        if(current>0 || (uiVisible && watched!=null)) idleSince=0;
        else if(idleSince==0) idleSince=SystemClock.elapsedRealtime();
        else if(SystemClock.elapsedRealtime()-idleSince>=12000) stopIfCurrent(lastStart);
    }
    /** Pieces, peers or HTTP connections, and files of one task for the details sheet; "" when unavailable. */
    private String describe(String gid) {
        try {
            JSONObject s=(JSONObject)engine.rpc("aria2.tellStatus",gid,new JSONArray(Arrays.asList(DETAIL)));
            String status=s.optString("status");
            boolean bt=s.optJSONObject("bittorrent")!=null;
            JSONObject out=new JSONObject().put("gid",gid).put("status",status).put("bt",bt)
              .put("bitfield",s.optString("bitfield")).put("numPieces",s.optLong("numPieces")).put("pieceLength",s.optLong("pieceLength"))
              .put("connections",s.optLong("connections")).put("numSeeders",s.optLong("numSeeders"))
              .put("uploadSpeed",s.optLong("uploadSpeed")).put("uploadLength",s.optLong("uploadLength")).put("dir",s.optString("dir"));
            JSONArray files=new JSONArray(), raw=s.optJSONArray("files");
            if (raw!=null) for (int i=0;i<raw.length() && i<2000;i++) {
                JSONObject f=raw.optJSONObject(i);
                if (f==null) continue;
                files.put(new JSONObject().put("index",f.optLong("index")).put("path",f.optString("path")).put("length",f.optLong("length"))
                  .put("done",f.optLong("completedLength")).put("selected",f.optString("selected","true").equals("true")));
            }
            out.put("files",files).put("fileCount",raw==null?0:raw.length());
            if ("active".equals(status)) {
                if (bt) out.put("peers",engine.rpc("aria2.getPeers",gid));
                else {
                    JSONArray servers=new JSONArray(), list=(JSONArray)engine.rpc("aria2.getServers",gid);
                    for (int i=0;i<list.length();i++) {
                        JSONArray inner=list.getJSONObject(i).optJSONArray("servers");
                        if (inner!=null) for (int k=0;k<inner.length();k++) {
                            JSONObject server=inner.getJSONObject(k);
                            servers.put(new JSONObject().put("uri",server.optString("currentUri")).put("speed",server.optLong("downloadSpeed")));
                        }
                    }
                    out.put("servers",servers);
                }
            }
            return out.toString();
        } catch (Exception e) { return ""; }
    }
    /** Running tasks followed by finished history, newest first. */
    private JSONArray shown(JSONArray display) {
        ArrayList<JSONObject> finals=new ArrayList<>(history.values());
        Collections.reverse(finals);
        for(JSONObject item:finals) display.put(item);
        return display;
    }
    private JSONObject record(JSONObject raw) throws JSONException {
        String name="";
        JSONObject bt=raw.optJSONObject("bittorrent");
        if(bt!=null && bt.optJSONObject("info")!=null) name=bt.optJSONObject("info").optString("name");
        String status=raw.optString("status"), gid=raw.getString("gid");
        boolean finished=status.equals("complete")||status.equals("error");
        JSONArray files=raw.optJSONArray("files");
        if(name.isEmpty() && files!=null) for(int i=0;i<files.length() && name.isEmpty();i++){
            JSONObject f=files.optJSONObject(i);
            if(f!=null && !f.optString("path").isEmpty()) name=new File(f.optString("path")).getName();
        }
        return new JSONObject().put("gid",gid).put("status",status)
          .put("name",name.isEmpty()?"正在获取文件信息":name).put("total",raw.optLong("totalLength"))
          .put("done",raw.optLong("completedLength")).put("speed",raw.optLong("downloadSpeed"))
          .put("error",raw.optString("errorMessage").replaceAll("(?i)(?:https?|magnet):\\S+","[链接]"))
          .put("paths",finished?paths(files,true):new JSONArray())
          .put("source",finished?source(raw,name):"").put("dir",finished?raw.optString("dir"):"")
          .put("choose",choosing.contains(gid));
    }
    /** Link to download the task again: a magnet for BitTorrent, otherwise the first HTTP(S) URI. */
    private static String source(JSONObject raw,String name) {
        String hash=raw.optString("infoHash");
        if(!hash.isEmpty()) return "magnet:?xt=urn:btih:"+hash+(name.isEmpty()||name.startsWith("[METADATA]")?"":"&dn="+Uri.encode(name));
        JSONArray files=raw.optJSONArray("files");
        JSONObject first=files==null?null:files.optJSONObject(0);
        JSONArray uris=first==null?null:first.optJSONArray("uris");
        JSONObject uri=uris==null?null:uris.optJSONObject(0);
        return uri==null?"":uri.optString("uri");
    }
    private static JSONArray paths(JSONArray files,boolean selectedOnly) {
        JSONArray paths=new JSONArray();
        if(files!=null) for(int i=0;i<files.length();i++){
            JSONObject f=files.optJSONObject(i);
            if(f==null || f.optString("path").isEmpty()) continue;
            if(!selectedOnly || f.optString("selected","true").equals("true")) paths.put(f.optString("path"));
        }
        return paths;
    }
    /** Waits briefly while a task is still in one of the given states. */
    private void awaitStatus(String gid,String... from) {
        List<String> states=Arrays.asList(from);
        for(int n=0;n<30;n++){
            String status;
            try { status=((JSONObject)engine.rpc("aria2.tellStatus",gid,new JSONArray().put("status"))).optString("status"); }
            catch (Exception e) { return; }
            if(!states.contains(status)) return;
            SystemClock.sleep(100);
        }
    }
    /** Deletes downloaded files, their aria2 control files and folders left empty, never outside the download roots. */
    private void deleteFiles(JSONArray paths) {
        if(paths==null) return;
        for(int i=0;i<paths.length();i++){
            File file=new File(paths.optString(i)), root=engine.rootOf(file);
            if(root==null) continue;
            try { file=file.getCanonicalFile(); } catch (IOException e) { continue; }
            file.delete();
            new File(file.getPath()+".aria2").delete();
            for(File dir=file.getParentFile(); dir!=null && dir.getPath().startsWith(root.getPath()+File.separator) && dir.delete(); dir=dir.getParentFile()) {}
        }
    }
    /** Tells the user a task finished: in the app when it is open, otherwise as a notification. */
    private void announce(JSONObject record) {
        boolean ok=record.optString("status").equals("complete");
        String name=record.optString("name");
        if (uiVisible) { problem((ok?"下载完成：":"下载失败：")+name); return; }
        tell(ok?"下载完成":"下载失败",name,ok?android.R.drawable.stat_sys_download_done:android.R.drawable.stat_notify_error,record.optString("gid"));
    }
    private void tell(String title,String text,int icon,String key) {
        Notification n=new Notification.Builder(this,RESULT).setSmallIcon(icon)
          .setContentTitle(title).setContentText(text).setContentIntent(openApp()).setAutoCancel(true).build();
        getSystemService(NotificationManager.class).notify((key.hashCode()&0x3fffffff)|0x40000000,n);
    }
    private void persist() {
        String now=new JSONArray(history.values()).toString();
        if(now.equals(lastHistory))return;
        FileOutputStream out=null;
        try { out=historyFile.startWrite();out.write(now.getBytes(StandardCharsets.UTF_8));historyFile.finishWrite(out);lastHistory=now; }
        catch(IOException e){if(out!=null)historyFile.failWrite(out);}
    }
    static void problem(String text){notice=text;noticeId++;}
    static String size(long b) {
        if(b<1024)return b+" B";
        String[] units={"KiB","MiB","GiB","TiB"};double n=b/1024.0;int i=0;
        while(n>=1024&&i<units.length-1){n/=1024;i++;}
        return String.format(Locale.ROOT,n>=10?"%.0f %s":"%.1f %s",n,units[i]);
    }
    private PendingIntent openApp() {
        return PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    /** percent: 0–100 shows progress, -1 an indeterminate bar, -2 no bar. */
    private Notification notification(String text,int percent) {
        Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
          .setContentTitle("轻流下载").setContentText(text).setContentIntent(openApp()).setOnlyAlertOnce(true).setOngoing(true);
        if(percent>=-1) b.setProgress(100,Math.max(percent,0),percent<0);
        return b.build();
    }
    @Override public void onTimeout(int startId,int fgsType) {
        problem("已达到 Android 后台下载时间限制，重新打开应用可继续");
        // Android expects the foreground service to stop promptly.
        stopSelf();
    }
    @Override public void onDestroy() {
        disposed=true; running=false;
        if(poll!=null)poll.cancel(false);
        WORKER.execute(() -> { if(engine!=null)engine.stop(); });
        super.onDestroy();
    }
}
