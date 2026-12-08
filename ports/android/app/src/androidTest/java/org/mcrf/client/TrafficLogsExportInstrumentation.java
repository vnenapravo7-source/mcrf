package org.mcrf.client;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/** SDK-only boundary checks also run against the minified isolated host. No VPN/network operations. */
public final class TrafficLogsExportInstrumentation extends Instrumentation {
    private boolean saveScreens;
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        saveScreens=arguments!=null&&"true".equals(arguments.getString("screens"));
        start();
    }
    private static void check(boolean value,String reason) {if(!value)throw new IllegalStateException(reason);}
    private static boolean filled(View row,String tag,String label) {
        View chip=row.findViewWithTag(tag);
        if(!(chip instanceof TextView)||!(chip.getBackground() instanceof GradientDrawable))return false;
        GradientDrawable background=(GradientDrawable)chip.getBackground();
        return label.contentEquals(((TextView)chip).getText())&&chip.isShown()&&chip.getGlobalVisibleRect(new Rect())
            &&background.getColor()!=null&&Color.alpha(background.getColor().getDefaultColor())>0
            &&Color.alpha(((TextView)chip).getCurrentTextColor())>0;
    }
    private void onUi(Runnable action) {
        AtomicReference<Throwable> failure=new AtomicReference<>();
        runOnMainSync(()->{
            try {action.run();} catch(Throwable error) {failure.set(error);}
        });
        Throwable error=failure.get();
        if(error!=null)throw new IllegalStateException("UI action failed: "+error.getMessage(),error);
    }
    private void awaitRow(View root,String title,String kind,String kindLabel,String level,String levelLabel,boolean open) {
        long deadline=SystemClock.elapsedRealtime()+15000;
        AtomicReference<String> status=new AtomicReference<>("list not mounted");
        java.util.concurrent.atomic.AtomicBoolean matched=new java.util.concurrent.atomic.AtomicBoolean();
        while(!matched.get()&&SystemClock.elapsedRealtime()<deadline) {
            onUi(()->{
                ListView list=root.findViewWithTag("logs-table");
                if(list==null)return;
                status.set("rows="+list.getCount()+", "+layoutState(list));
                if(!list.isShown()||list.getWidth()==0||list.getHeight()==0)return;
                for(int index=0;index<list.getChildCount();index++) {
                    View row=list.getChildAt(index);
                    if(!hasTitle(row,title))continue;
                    if(filled(row,"log-kind-"+kind,kindLabel)&&filled(row,"log-level-"+level,levelLabel)) {
                        if(open) {
                            int position=list.getFirstVisiblePosition()+index;
                            check(list.performItemClick(row,position,list.getAdapter().getItemId(position)),"JOURNAL_ROW_CLICK_FAILED");
                        }
                        matched.set(true);
                        return;
                    }
                    status.set(status.get()+", summary visible, chips missing or unmeasured");
                    list.setSelectionFromTop(list.getFirstVisiblePosition()+index,0);
                    return;
                }
                // The isolated fixture is small. Locate its adapter row, then scroll the real list to verify the chips.
                for(int position=0;position<list.getCount();position++) {
                    if(hasTitle(list.getAdapter().getView(position,null,list),title)) {
                        list.setSelectionFromTop(position,0);
                        status.set(status.get()+", summary found at "+position);
                        return;
                    }
                }
            });
            if(!matched.get())SystemClock.sleep(80);
        }
        check(matched.get(),"JOURNAL_ROW_MISSING: "+title+" ("+status.get()+")");
    }
    private static String layoutState(View leaf) {
        PowerManager power=leaf.getContext().getSystemService(PowerManager.class);
        StringBuilder details=new StringBuilder("interactive=").append(power!=null&&power.isInteractive())
            .append(", focused=").append(leaf.hasWindowFocus())
            .append(", windowVisibility=").append(leaf.getWindowVisibility()).append(", ancestors=");
        for(View view=leaf;view!=null;view=view.getParent() instanceof View?(View)view.getParent():null) {
            if(view!=leaf)details.append(" <- ");
            details.append(view.getTag() instanceof String?view.getTag():view.getClass().getSimpleName())
                .append(':').append(view.getWidth()).append('x').append(view.getHeight())
                .append("/measured=").append(view.getMeasuredWidth()).append('x').append(view.getMeasuredHeight())
                .append("/visibility=").append(view.getVisibility())
                .append("/laidOut=").append(view.isLaidOut());
        }
        return details.toString();
    }
    private static boolean hasTitle(View row,String title) {
        return String.valueOf(row.getContentDescription()).startsWith(title+", ");
    }
    private void capture(android.app.UiAutomation automation,Context context,String name) throws Exception {
        if(!saveScreens)return;
        automation.waitForIdle(200,5000);
        android.graphics.Bitmap bitmap=automation.takeScreenshot();
        check(bitmap!=null,"SCREEN_CAPTURE_FAILED");
        try(java.io.FileOutputStream file=new java.io.FileOutputStream(new File(context.getExternalFilesDir(null),name+".png"))) {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,file),"SCREEN_SAVE_FAILED");
        } finally {bitmap.recycle();}
    }
    private static boolean hasExactLabel(android.view.accessibility.AccessibilityNodeInfo window,String label) {
        for(android.view.accessibility.AccessibilityNodeInfo node:window.findAccessibilityNodeInfosByText(label))
            if(label.contentEquals(node.getText()==null?"":node.getText())&&node.isVisibleToUser())return true;
        return false;
    }
    private static void dismissUpdateNotice(android.app.UiAutomation automation) {
        android.view.accessibility.AccessibilityNodeInfo window=automation.getRootInActiveWindow();
        if(window==null||!hasExactLabel(window,"Обновление MCRF"))return;
        for(android.view.accessibility.AccessibilityNodeInfo button:window.findAccessibilityNodeInfosByText("Позже"))
            if(button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))return;
    }
    private static View described(View root,String text) {
        if(text.contentEquals(root.getContentDescription()==null?"":root.getContentDescription()))return root;
        if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++) {
            View found=described(((ViewGroup)root).getChildAt(i),text);if(found!=null)return found;
        }
        return null;
    }
    @Override public void onStart() {
        Bundle result=new Bundle();Activity activity=null;File log=null;byte[] previous=null;boolean existed=false;
        boolean logReplaced=false;File shared=null;
        ActivityMonitor monitor=null;int code=Activity.RESULT_CANCELED;
        AtomicReference<android.content.ClipData> previousClipboard=new AtomicReference<>();boolean clipboardTouched=false;
        try {
            Context context=getTargetContext();String pkg=context.getPackageName();
            check(pkg.equals("org.mcrf.client.onboardingfixture"),"ISOLATED_HOST_REQUIRED");
            android.app.ActivityManager manager=(android.app.ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
            for(android.app.ActivityManager.RunningServiceInfo service:manager.getRunningServices(100))
                check(!service.service.getClassName().equals("org.mcrf.client.McrfVpnService"),"STOP_FIXTURE_VPN_FIRST");
            log=new File(context.getFilesDir(),"client.log");existed=log.exists();if(existed)previous=Files.readAllBytes(log.toPath());
            String stamp=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.ROOT).format(new Date());
            String synthetic=stamp+" [Восстановление] CONNECTING · READY · попытка 0\n"+
                stamp+" [Движки] QWDTT · +20 мс · Подготовка транспорта; лимит сети 60000 мс; замер=false\n"+
                stamp+" [Правила маршрутизации] Сессия 999/1/123 · Правило 1/1: example.invalid -> proxy\n"+
                stamp+" [Настройки подключения] Сессия 999/1/124 · runtime-test-only\n"+
                stamp+" [Восстановление] CONNECTED · READY · попытка 0\n"+
                stamp+" [Проверка трафика] Контрольный узел 1: ошибка · ошибка DNS при контрольном запросе\n"+
                stamp+" [Проверка трафика] Итог проверки сайтов: ошибка через системный VPN; уточняем этап на входе и выходе движка.\n"+
                stamp+" [Восстановление] STOPPED · MANUAL_STOP · попытка 0\n"+
                stamp+" [Движки] QWDTT · Остановка: процесс ещё работает; мягкий лимит 10 с.\n"+
                stamp+" [Клиент] Соединение остановлено; ресурсы освобождены\n"+
                stamp+" [Установка движка] steer · APK 18 · Начата загрузка APK\n"+
                stamp+" [Установка движка] steer · APK 18 · APK передан Android · запрос=36001\n"+
                stamp+" [Установка движка] steer · Ошибка установки · Проверка безопасности не пройдена · запрос=36001 · INSTALL_RESULT=-22\n"+
                stamp+" [Подписки] Очередь обновления подписок\n";
            logReplaced=true;
            Files.write(log.toPath(),synthetic.getBytes(StandardCharsets.UTF_8));
            activity=startActivitySync(new Intent().setClassName(pkg,"org.mcrf.client.MainActivity")
                .putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            final Activity active=activity;View root=active.getWindow().getDecorView();
            onUi(()->active.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
            long deadline=SystemClock.elapsedRealtime()+20000;AtomicReference<View> logs=new AtomicReference<>();
            while(logs.get()==null&&SystemClock.elapsedRealtime()<deadline) {
                onUi(()->{
                    View entry=described(root,"Логи");
                    if(entry==null)entry=described(root,"Статистика");
                    logs.set(entry);
                });
                if(logs.get()==null)SystemClock.sleep(80);
            }
            check(logs.get()!=null,"LOGS_TAB_MISSING");onUi(()->logs.get().performClick());
            deadline=SystemClock.elapsedRealtime()+10000;
            AtomicReference<ViewGroup> modes=new AtomicReference<>();
            while(modes.get()==null&&SystemClock.elapsedRealtime()<deadline) {
                onUi(()->modes.set(root.findViewWithTag("logs-mode")));
                if(modes.get()==null)SystemClock.sleep(80);
            }
            check(modes.get()!=null&&modes.get().getChildCount()==3,"LOGS_SECTIONS_MISSING");
            onUi(()->modes.get().getChildAt(0).performClick());
            AtomicReference<View> copy=new AtomicReference<>();
            deadline=SystemClock.elapsedRealtime()+15000;
            while(copy.get()==null&&SystemClock.elapsedRealtime()<deadline) {
                onUi(()->copy.set(root.findViewWithTag("logs-copy")));if(copy.get()==null)SystemClock.sleep(80);
            }
            check(copy.get()!=null,"COPY_ACTION_MISSING");
            android.app.UiAutomation automation=getUiAutomation();
            automation.waitForIdle(200,5000);
            dismissUpdateNotice(automation);
            awaitRow(root,"Очередь обновления подписок","SUBSCRIPTIONS","Подписки","INFO","Инфо",false);
            awaitRow(root,"VPN подключён, сайты не ответили на проверку","CONNECTION","Подключение","ERROR","Ошибка",false);
            awaitRow(root,"Соединение отключено","CONNECTION","Подключение","INFO","Инфо",false);
            onUi(()->((Spinner)root.findViewWithTag("logs-filter")).setSelection(1));
            String installTitle="Не удалось установить движок · STEER";
            awaitRow(root,installTitle,"ENGINE","Ядро","ERROR","Ошибка",false);
            dismissUpdateNotice(automation);
            automation.waitForIdle(200,5000);
            capture(automation,context,"audit-log-list");
            awaitRow(root,installTitle,"ENGINE","Ядро","ERROR","Ошибка",true);
            deadline=SystemClock.elapsedRealtime()+5000;
            android.view.accessibility.AccessibilityNodeInfo dialog=null;
            while(SystemClock.elapsedRealtime()<deadline) {
                dialog=automation.getRootInActiveWindow();
                if(dialog!=null&&hasExactLabel(dialog,"Ядро")&&hasExactLabel(dialog,"Ошибка"))break;
                SystemClock.sleep(80);
            }
            capture(automation,context,"audit-log-details");
            check(dialog!=null&&hasExactLabel(dialog,"Ядро")&&hasExactLabel(dialog,"Ошибка"),"DETAIL_CATEGORY_OR_LEVEL_MISSING");
            java.util.List<android.view.accessibility.AccessibilityNodeInfo> close=dialog.findAccessibilityNodeInfosByText("Закрыть");
            check(!close.isEmpty()&&close.get(0).performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK),"DETAIL_CLOSE_FAILED");
            automation.waitForIdle(200,5000);
            onUi(()->previousClipboard.set(((ClipboardManager)active.getSystemService(Context.CLIPBOARD_SERVICE)).getPrimaryClip()));
            clipboardTouched=true;onUi(()->root.findViewWithTag("logs-copy").performClick());
            AtomicReference<String> payload=new AtomicReference<>("");deadline=SystemClock.elapsedRealtime()+10000;
            while(!payload.get().contains("момент экспорта")&&SystemClock.elapsedRealtime()<deadline) {
                onUi(()->{
                    ClipboardManager clipboard=(ClipboardManager)active.getSystemService(Context.CLIPBOARD_SERVICE);
                    if(clipboard.hasPrimaryClip())payload.set(clipboard.getPrimaryClip().getItemAt(0).coerceToText(active).toString());
                });
                if(!payload.get().contains("момент экспорта"))SystemClock.sleep(80);
            }
            String text=payload.get();
            check(text.contains("момент экспорта"),"FRESH_SETTINGS_MISSING");
            check(text.contains("VPN и прокси")&&text.contains("ipv4Compatibility")&&text.contains("hideVpnFromApps"),"VPN_FLAGS_MISSING");
            check(text.contains("Выбранный DNS"),"SELECTED_DNS_MISSING");
            check(!text.contains("Снимок настроек не прочитан"),"SETTINGS_READ_FAILED");
            check(text.contains("example.invalid")&&text.contains("runtime-test-only"),"FILTER_DISCARDED_RUNTIME_CONTEXT");
            check(text.contains("ошибка DNS при контрольном запросе"),"TRAFFIC_REASON_MISSING");
            check(text.contains("лимит сети 60000 мс"),"GROUPED_CONNECTION_STEPS_MISSING");
            check(text.contains("Начата загрузка APK")&&text.contains("INSTALL_RESULT=-22"),"GROUPED_INSTALL_STEPS_MISSING");
            String arrival=stamp+" [Проверка трафика] Ошибка, появившаяся после копирования\n";
            Files.write(log.toPath(),arrival.getBytes(StandardCharsets.UTF_8),java.nio.file.StandardOpenOption.APPEND);
            java.util.Set<String> oldExports=new java.util.HashSet<>();
            String[] beforeFiles=context.getCacheDir().list();
            if(beforeFiles!=null)java.util.Collections.addAll(oldExports,beforeFiles);
            monitor=addMonitor(new IntentFilter(Intent.ACTION_CHOOSER),new ActivityResult(Activity.RESULT_CANCELED,null),true);
            onUi(()->root.findViewWithTag("logs-share-file").performClick());
            deadline=SystemClock.elapsedRealtime()+10000;
            while(monitor.getHits()==0&&SystemClock.elapsedRealtime()<deadline)SystemClock.sleep(60);
            check(monitor.getHits()>0,"SHARE_CHOOSER_NOT_REACHED");
            deadline=SystemClock.elapsedRealtime()+10000;
            while(shared==null&&SystemClock.elapsedRealtime()<deadline) {
                File[] files=context.getCacheDir().listFiles((dir,name)->name.startsWith("mcrf-logs-")&&name.endsWith(".txt"));
                if(files!=null)for(File file:files)if(!oldExports.contains(file.getName()))shared=file;
                if(shared==null)SystemClock.sleep(80);
            }
            check(shared!=null,"SHARE_FILE_MISSING");
            check(java.util.Arrays.equals(Files.readAllBytes(shared.toPath()),text.getBytes(StandardCharsets.UTF_8)),"CLIPBOARD_AND_TXT_DIFFER");
            check(shared.delete(),"TEMP_EXPORT_CLEANUP_FAILED");
            shared=null;
            result.putString("result","PASS isolated: grouped VPN start and stop, category/result tags, saved DNS/VPN flags, filtered runtime rules, clipboard and TXT");
            code=Activity.RESULT_OK;
        } catch(Throwable error) {result.putString("error",error.getClass().getSimpleName()+": "+error.getMessage());}
        finally {
            if(monitor!=null)removeMonitor(monitor);
            try {
                if(activity!=null){Activity active=activity;boolean restoreClipboard=clipboardTouched;onUi(()->{
                    try {
                        if(restoreClipboard) {
                            ClipboardManager clipboard=(ClipboardManager)active.getSystemService(Context.CLIPBOARD_SERVICE);
                            if(previousClipboard.get()!=null)clipboard.setPrimaryClip(previousClipboard.get());else clipboard.clearPrimaryClip();
                        }
                    } finally {active.finish();}
                });}
            } catch(RuntimeException error){result.putString("activityCleanupError",error.getClass().getSimpleName());code=Activity.RESULT_CANCELED;}
            try {if(logReplaced){if(existed)Files.write(log.toPath(),previous);else Files.deleteIfExists(log.toPath());}}
            catch(Exception error){result.putString("cleanupError",error.getClass().getSimpleName());code=Activity.RESULT_CANCELED;}
            try {if(shared!=null)Files.deleteIfExists(shared.toPath());}
            catch(Exception error){result.putString("exportCleanupError",error.getClass().getSimpleName());code=Activity.RESULT_CANCELED;}
            finish(code,result);
        }
    }
}
