package dev.presoul.streamline;

import android.content.Context;
import android.net.*;
import androidx.annotation.NonNull;
import androidx.work.*;
import java.util.concurrent.TimeUnit;

public final class TrackerWorker extends Worker {
    public TrackerWorker(@NonNull Context context,@NonNull WorkerParameters params){super(context,params);}
    @NonNull @Override public Result doWork(){
        Context c=getApplicationContext();
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        NetworkCapabilities caps=cm==null?null:cm.getNetworkCapabilities(cm.getActiveNetwork());
        if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))return Result.retry();
        return new TrackerStore(c).refresh(false)?Result.success():Result.retry();
    }
    static void schedule(Context c){
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("tracker-refresh",ExistingPeriodicWorkPolicy.KEEP,
            new PeriodicWorkRequest.Builder(TrackerWorker.class,24,TimeUnit.HOURS)
              .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()).build());
    }
}
