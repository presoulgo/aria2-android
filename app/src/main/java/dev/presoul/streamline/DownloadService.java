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
    static final String INSPECT="inspect", ADD="add", TORRENT="torrent", PAUSE="pause", RESUME="resume", REMOVE="remove";
    static volatile String snapshot="[]", notice="";
    static volatile long noticeId;
    static volatile boolean running, uiVisible;
    private static final ScheduledThreadPoolExecutor WORKER = new ScheduledThreadPoolExecutor(1);
    private static final int NOTIFICATION=214;
    private static final String CHANNEL="transfers";
    private static final String[] KEYS={"gid","status","totalLength","completedLength","downloadSpeed","uploadSpeed","files","bittorrent","errorMessage","followedBy","following"};
    private final Handler main=new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String,JSONObject> history=new LinkedHashMap<>();
    private Engine engine;
    private AtomicFile historyFile;
    private ScheduledFuture<?> poll;
    private volatile boolean disposed;
    private volatile int lastStart;
    private long idleSince, lastPoll;
    private String lastHistory="";
    private String lastNotification="";
    private boolean initialized;
    @Override public void onCreate() {
        super.onCreate();
        running=true;
        engine = new Engine(this);
        historyFile = new AtomicFile(new File(getFilesDir(),"completed.json"));
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL,"下载任务",NotificationManager.IMPORTANCE_LOW));
    }
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public int onStartCommand(Intent i,int flags,int id) {
        lastStart=id;
        try { startForeground(NOTIFICATION, notification("正在准备…")); }
        catch (RuntimeException e) { problem("Android 暂时不允许启动后台下载"); stopSelf(id); return START_NOT_STICKY; }
        final String op=i==null?INSPECT:i.getAction();
        final String value=i==null?null:i.getStringExtra("value");
        final Uri uri=i==null?null:i.getData();
        WORKER.execute(() -> {
            if (disposed) return;
            idleSince=0;lastNotification="";
            try {
                if (!initialized) {
                    try {
                        JSONArray cached = new JSONArray(new String(historyFile.readFully(),StandardCharsets.UTF_8));
                        for(int j=0;j<cached.length();j++){JSONObject o=cached.getJSONObject(j);history.put(o.getString("gid"),o);}
                        snapshot=cached.toString();
                    } catch (Exception ignored) {}
                    initialized=true;
                }
                if (REMOVE.equals(op) && history.remove(value)!=null) {
                    persist();
                    if (engine.alive()) try { engine.rpc("aria2.removeDownloadResult",value); } catch (Exception ignored) {}
                } else {
                    engine.start();
                    switch (op==null?INSPECT:op) {
                        case ADD:
                            if (value==null || value.length()>16000) throw new IOException("链接无效");
                            URI link = URI.create(value);
                            String scheme=String.valueOf(link.getScheme()).toLowerCase(Locale.ROOT);
                            JSONObject opts = new JSONObject();
                            if ("magnet".equals(scheme)) {
                                String trackers=new TrackerStore(this).effective();
                                if (!trackers.isEmpty()) opts.put("bt-tracker",trackers);
                            } else if (!("http".equals(scheme)||"https".equals(scheme)) || link.getHost()==null) {
                                throw new IOException("仅支持 HTTP、HTTPS 或磁力链接");
                            }
                            engine.rpc("aria2.addUri",new JSONArray().put(value),opts);
                            break;
                        case TORRENT:
                            if (uri==null || !"content".equals(uri.getScheme())) throw new IOException("请选择种子文件");
                            try (InputStream in=getContentResolver().openInputStream(uri)) {
                                engine.rpc("aria2.addTorrent",Base64.encodeToString(Engine.read(in,2*1024*1024),Base64.NO_WRAP),new JSONArray(),new JSONObject());
                            }
                            break;
                        case PAUSE: engine.rpc("aria2.forcePause",value); break;
                        case RESUME: engine.rpc("aria2.unpause",value); break;
                        case REMOVE: engine.rpc("aria2.forceRemove",value); break;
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
    private void stopIfCurrent(int id) { main.post(() -> {if (!disposed && lastStart==id) stopSelf(id);}); }
    private void refresh() throws Exception {
        if (!engine.alive()) { snapshot=new JSONArray(history.values()).toString(); return; }
        JSONArray fields=new JSONArray(Arrays.asList(KEYS));
        JSONArray active=(JSONArray)engine.rpc("aria2.tellActive",fields);
        JSONArray waiting=(JSONArray)engine.rpc("aria2.tellWaiting",0,300,fields);
        JSONArray stopped=(JSONArray)engine.rpc("aria2.tellStopped",0,150,fields);
        JSONArray display=new JSONArray();
        int current=active.length(); long speed=0;
        for (JSONArray list : new JSONArray[]{active,waiting}) for(int j=0;j<list.length();j++){
            JSONObject o=list.getJSONObject(j);
            if (o.optString("status").equals("waiting")) current++;
            speed+=o.optLong("downloadSpeed");
            display.put(record(o));
        }
        for(int j=stopped.length()-1;j>=0;j--){
            JSONObject o=stopped.getJSONObject(j);
            String status=o.optString("status");
            if ((status.equals("complete")||status.equals("error")) && o.optJSONArray("followedBy")==null)
                history.put(o.getString("gid"),record(o));
        }
        while(history.size()>150) history.remove(history.keySet().iterator().next());
        persist();
        ArrayList<JSONObject> finals=new ArrayList<>(history.values());
        Collections.reverse(finals);
        for(JSONObject item:finals) display.put(item);
        snapshot=display.toString();
        String text=current>0?current+" 个任务 · "+size(speed)+"/s":"等待任务";
        if(!text.equals(lastNotification)){
            lastNotification=text;
            getSystemService(NotificationManager.class).notify(NOTIFICATION,notification(text));
        }
        if(current>0) idleSince=0;
        else if(idleSince==0) idleSince=SystemClock.elapsedRealtime();
        else if(SystemClock.elapsedRealtime()-idleSince>=12000) stopIfCurrent(lastStart);
    }
    private JSONObject record(JSONObject raw) throws JSONException {
        String name="";
        JSONObject bt=raw.optJSONObject("bittorrent");
        if(bt!=null && bt.optJSONObject("info")!=null) name=bt.optJSONObject("info").optString("name");
        JSONArray paths=new JSONArray(), files=raw.optJSONArray("files");
        if(files!=null) for(int i=0;i<files.length();i++){
            JSONObject f=files.optJSONObject(i);
            if(f==null)continue;
            String path=f.optString("path");
            if(!path.isEmpty()) {
                if(name.isEmpty()) name=new File(path).getName();
                if (raw.optString("status").equals("complete") && f.optString("selected","true").equals("true")) paths.put(path);
            }
        }
        return new JSONObject().put("gid",raw.getString("gid")).put("status",raw.optString("status"))
          .put("name",name.isEmpty()?"正在获取文件信息":name).put("total",raw.optLong("totalLength"))
          .put("done",raw.optLong("completedLength")).put("speed",raw.optLong("downloadSpeed"))
          .put("error",raw.optString("errorMessage").replaceAll("(?i)(?:https?|magnet):\\S+","[链接]")).put("paths",paths);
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
    private Notification notification(String text) {
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
          .setContentTitle("轻流下载").setContentText(text).setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true).build();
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
