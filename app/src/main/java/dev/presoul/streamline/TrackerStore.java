package dev.presoul.streamline;

import android.content.Context;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.net.ssl.HttpsURLConnection;

final class TrackerStore {
    private final Context context;
    private static final long DAY=86_400_000L;
    TrackerStore(Context c){context=c.getApplicationContext();}
    private android.content.SharedPreferences prefs(){return context.getSharedPreferences("trackers",0);}
    String source(){return prefs().getString("source",TrackerList.DEFAULT_SOURCE);}
    String manual(){return prefs().getString("manual","");}
    static boolean validSource(String value){
        try{
            URI u=URI.create(value);
            return value.length()<2048 && "https".equalsIgnoreCase(u.getScheme()) && u.getHost()!=null && u.getUserInfo()==null && u.getFragment()==null;
        }catch(IllegalArgumentException e){return false;}
    }
    void setSource(String value){prefs().edit().putString("source",value).remove("manual").apply();}
    void setManual(String list){prefs().edit().putString("manual",list).apply();}
    private File cache(String value) throws Exception {
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        return new File(context.getCacheDir(),"trackers-"+android.util.Base64.encodeToString(digest,android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|android.util.Base64.NO_PADDING));
    }
    long lastUpdate(){
        try{return cache(source()).lastModified();}catch(Exception e){return 0;}
    }
    String effective(){
        String manual=manual();
        if(!manual.isEmpty())return manual;
        String selected=source();
        try(InputStream in=new FileInputStream(cache(selected))){
            String list=TrackerList.normalize(new String(Engine.read(in,32768),StandardCharsets.UTF_8));
            if(!list.isEmpty())return list;
        }catch(Exception ignored){}
        if(selected.equals(TrackerList.DEFAULT_SOURCE))try(InputStream in=context.getAssets().open("default-trackers.txt")){
            return TrackerList.normalize(new String(Engine.read(in,32768),StandardCharsets.UTF_8));
        }catch(IOException ignored){}
        return "";
    }
    boolean refresh(boolean force) {
        if(!manual().isEmpty())return true;
        String selected=source();
        HttpsURLConnection c=null;
        try{
            File file=cache(selected);
            long age=System.currentTimeMillis()-file.lastModified();
            if(!force && file.exists() && age>=0 && age<DAY)return true;
            c=(HttpsURLConnection)new URL(selected).openConnection();
            c.setInstanceFollowRedirects(false);c.setConnectTimeout(3000);c.setReadTimeout(3000);
            if(c.getResponseCode()!=200)return false;
            String list;
            try(InputStream in=c.getInputStream()){list=TrackerList.normalize(new String(Engine.read(in,32768),StandardCharsets.UTF_8));}
            if(list.isEmpty())return false;
            File temp=File.createTempFile("trackers-incoming-",".cache",context.getCacheDir());
            try{
                try(OutputStream out=new FileOutputStream(temp)){out.write(list.getBytes(StandardCharsets.UTF_8));}
                return temp.renameTo(file);
            }finally{temp.delete();}
        }catch(Exception e){return false;}finally{if(c!=null)c.disconnect();}
    }
}
