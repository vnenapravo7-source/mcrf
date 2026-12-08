package org.mcrf.usageprobe;

import android.app.Activity;
import android.app.AppOpsManager;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Permission/API control, not a VPN application or a proposed production launcher. */
public final class ProbeActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(24*getResources().getDisplayMetrics().density);body.setPadding(pad,pad,pad,pad);
        TextView text=new TextView(this);text.setText("Проверка UsageStats без Accessibility\n\nНет VPN-движка, Интернета, ADB, Shizuku или управления приложениями. Данные остаются на устройстве. Это отдельная проверка разрешения, а не переключатель VPN.");
        body.addView(text);
        Button permission=new Button(this);permission.setText("Доступ к статистике использования");
        permission.setOnClickListener(v->startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS,android.net.Uri.parse("package:"+getPackageName()))));body.addView(permission);
        Button start=new Button(this);start.setText("Запустить локальную проверку");start.setOnClickListener(v->{
            if(getSystemService(AppOpsManager.class).unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,android.os.Process.myUid(),getPackageName())==AppOpsManager.MODE_ALLOWED)
                startForegroundService(new Intent(this,ProbeService.class));
            else android.widget.Toast.makeText(this,"Сначала разрешите доступ к статистике",android.widget.Toast.LENGTH_LONG).show();
        });body.addView(start);
        Button stop=new Button(this);stop.setText("Остановить проверку");stop.setOnClickListener(v->stopService(new Intent(this,ProbeService.class)));body.addView(stop);
        setContentView(body);
    }
}
