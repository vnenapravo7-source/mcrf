package org.mcrf.usageprobe;

import android.app.*;
import android.app.usage.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;

public final class ProbeService extends Service {
    private HandlerThread thread;
    private Handler worker;
    private volatile boolean ended;
    private long previous;
    private long count;
    private final BroadcastReceiver screen=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            worker.removeCallbacksAndMessages(null);
            if(!Intent.ACTION_SCREEN_OFF.equals(intent.getAction()))worker.post(poll);
        }
    };
    private final Runnable poll=new Runnable(){@Override public void run(){
        if(ended||!getSystemService(PowerManager.class).isInteractive()||getSystemService(KeyguardManager.class).isKeyguardLocked())return;
        long now=System.currentTimeMillis();
        try{
            UsageEvents events=getSystemService(UsageStatsManager.class).queryEvents(previous==0?now:previous,now);
            UsageEvents.Event event=new UsageEvents.Event();
            if(events!=null)while(events.hasNextEvent()){events.getNextEvent(event);if(event.getEventType()==UsageEvents.Event.ACTIVITY_RESUMED)count++;}
            previous=now;
        }catch(SecurityException denied){stopSelf();return;}
        worker.postDelayed(this,100);
    }};
    @Override public void onCreate(){
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("probe","Локальная проверка UsageStats",NotificationManager.IMPORTANCE_LOW));
        Notification notification=new Notification.Builder(this,"probe").setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle("Локальная проверка UsageStats").setContentText("Без Accessibility и доступа к Интернету").setOngoing(true).build();
        if(Build.VERSION.SDK_INT>=34)startForeground(1,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);else startForeground(1,notification);
        thread=new HandlerThread("usage-probe",android.os.Process.THREAD_PRIORITY_BACKGROUND);thread.start();worker=new Handler(thread.getLooper());
        registerReceiver(screen,new IntentFilter(){ {addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_USER_PRESENT);} });
        worker.post(poll);
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){return START_NOT_STICKY;}
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onDestroy(){ended=true;unregisterReceiver(screen);worker.removeCallbacksAndMessages(null);thread.quitSafely();super.onDestroy();}
}
