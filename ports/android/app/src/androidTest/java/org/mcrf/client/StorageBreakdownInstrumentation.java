package org.mcrf.client;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import android.system.StructStat;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Same-signature attach-only counters. Use --no-restart WITHOUT -w/proto/UI automation. */
public final class StorageBreakdownInstrumentation extends Instrumentation {
    private static final String TARGET="org.mcrf.client";
    private final Map<String,long[]> categories=new HashMap<>();
    private final Set<String> seen=new HashSet<>();
    private long deadline;
    private int visited;
    private boolean complete=true;
    private String generation="";
    private String auditId="";
    private volatile boolean liveAttach=false;

    // Reject fresh startup before Android installs product ContentProviders.
    @Override public Application newApplication(ClassLoader loader,String name,Context context)
            throws InstantiationException,IllegalAccessException,ClassNotFoundException {
        if(!liveAttach)throw new IllegalStateException("Storage audit requires attach without restart");
        return super.newApplication(loader,name,context);
    }
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        liveAttach=true;
        if(arguments==null||!"true".equals(arguments.getString("storage_read_only"))) {
            finish(Activity.RESULT_CANCELED,new Bundle());return;
        }
        auditId=arguments.getString("audit_id","");
        if(!auditId.matches("[0-9a-f-]{36}")){finish(Activity.RESULT_CANCELED,new Bundle());return;}
        start();
    }
    @Override public void onStart() {
        Bundle report=new Bundle();int code=Activity.RESULT_CANCELED;
        try {
            Context context=getTargetContext();
            if(!TARGET.equals(context.getPackageName())||Process.myUid()!=context.getApplicationInfo().uid)
                throw new SecurityException();
            File pointer=new File(context.getFilesDir(),"active-profile.txt");
            if(pointer.isFile()&&pointer.length()<=128&&!java.nio.file.Files.isSymbolicLink(pointer.toPath())) {
                byte[] bytes=new byte[(int)pointer.length()];
                try(FileInputStream input=new FileInputStream(pointer)) {
                    if(input.read(bytes)==bytes.length) {
                        String value=new String(bytes,java.nio.charset.StandardCharsets.US_ASCII);
                        if(value.matches("mcrf-store-[0-9a-f-]{36}"))generation=value;
                    }
                }
            }
            deadline=SystemClock.elapsedRealtime()+20_000;
            walk(context.getDataDir(),"");
            Context device=context.createDeviceProtectedStorageContext();
            if(device.getDataDir().exists()&&!device.getDataDir().getCanonicalFile().equals(context.getDataDir().getCanonicalFile()))walk(device.getDataDir(),"");
            List<Map.Entry<String,long[]>> rows=new ArrayList<>(categories.entrySet());
            rows.sort((a,b)->Long.compare(b.getValue()[0],a.getValue()[0]));
            StringBuilder text=new StringBuilder();long total=0;
            for(Map.Entry<String,long[]> row:rows) {
                total+=row.getValue()[0];
                text.append(row.getKey()).append('\t').append(row.getValue()[0]).append('\t').append(row.getValue()[1]).append('\n');
            }
            StorageStats stats=context.getSystemService(StorageStatsManager.class)
                .queryStatsForPackage(context.getApplicationInfo().storageUuid,TARGET,Process.myUserHandle());
            report.putLong("appBytes",stats.getAppBytes());report.putLong("dataBytes",stats.getDataBytes());report.putLong("cacheBytes",stats.getCacheBytes());
            report.putLong("countedAllocatedBytes",total);report.putBoolean("complete",complete);
            report.putString("categories",text.toString());report.putString("mode","metadata only; attached to an existing process");
            code=Activity.RESULT_OK;
        }catch(Exception error) {report.putString("errorType",error.getClass().getSimpleName());}
        android.util.Log.i("MCRFStorage",auditId+" status="+code+" complete="+complete);
        for(String key:report.keySet()) {
            if("categories".equals(key)) {
                for(String row:report.getString(key,"").split("\\n"))if(!row.isEmpty())android.util.Log.i("MCRFStorage",auditId+" category="+row);
            }else android.util.Log.i("MCRFStorage",auditId+" "+key+"="+report.get(key));
        }
        android.util.Log.i("MCRFStorage",auditId+" END");
        finish(code,report);
    }
    private void walk(File file,String relative) {
        if(!complete)return;
        if(++visited>100_000||SystemClock.elapsedRealtime()>deadline){complete=false;return;}
        try {
            if(java.nio.file.Files.isSymbolicLink(file.toPath()))return;
            StructStat stat=Os.lstat(file.getAbsolutePath());
            if(!seen.add(stat.st_dev+":"+stat.st_ino))return;
            if(file.isDirectory()) {
                File[] children=file.listFiles();
                if(children==null){complete=false;return;}
                for(File child:children)walk(child,relative.isEmpty()?child.getName():relative+"/"+child.getName());
            }else if(file.isFile()) {
                String group=classify(relative);long[] value=categories.get(group);
                if(value==null){value=new long[2];categories.put(group,value);}
                value[0]+=stat.st_blocks*512;value[1]++;
            }
        }catch(Exception ignored){complete=false;}
    }
    private String classify(String path) {
        if(path.startsWith("no_backup/version-archive/"+TARGET+"/"))return "Архив APK приложения";
        if(path.startsWith("no_backup/version-archive/"))return "Архивы APK движков";
        if(path.startsWith("files/mcrf-geodata/"))return path.contains(".dat")?"Геобазы DAT":"Подготовленные геосписки";
        if(path.startsWith("files/mcrf-routing-providers/"))return "Кэш списков правил";
        if(path.startsWith("files/received-routing/"))return "Полученные серверные правила";
        if(path.startsWith("app_webview"))return "Веб-данные входа и CAPTCHA";
        if(path.startsWith("files/mcrf-store-"))return !generation.isEmpty()&&path.startsWith("files/"+generation+"/")?"Текущие профили и настройки":"Предыдущие наборы настроек";
        if(path.matches("files/(profile|connections|routing|preferences)\\.enc(?:\\..*)?"))return generation.isEmpty()?"Текущие профили и настройки":"Предыдущие наборы настроек";
        if(path.startsWith("files/change-history"))return "История изменений";
        if(path.startsWith("files/client.log")||path.startsWith("files/traffic-journal"))return "Журналы";
        if(path.startsWith("no_backup/")&&path.endsWith(".font"))return "Пользовательские шрифты";
        if(path.startsWith("cache/")&&path.endsWith(".apk"))return "Временные APK установщика";
        if(path.startsWith("cache/")||path.startsWith("code_cache/"))return "Прочий кэш";
        if(path.startsWith("databases/"))return "Базы данных";
        if(path.startsWith("shared_prefs/"))return "Параметры Android";
        return "Прочие файлы";
    }
}
