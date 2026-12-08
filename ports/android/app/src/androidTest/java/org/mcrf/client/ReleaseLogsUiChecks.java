package org.mcrf.client;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** Check the current journal, live connections and statistics on the minified APK. */
final class ReleaseLogsUiChecks {
    private static void check(boolean value, String reason) {
        if (!value) throw new IllegalStateException(reason);
    }

    private static View described(View view, String label) {
        if (view.isClickable() && label.equals(String.valueOf(view.getContentDescription()))) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = described(group.getChildAt(i), label);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static void onMain(Instrumentation test, Runnable action) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        test.runOnMainSync(() -> {
            try { action.run(); }
            catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new Exception(failure.get().getMessage(), failure.get());
    }

    private static View await(Instrumentation test, View root, String tag, String description) throws Exception {
        AtomicReference<View> found = new AtomicReference<>();
        long limit = SystemClock.elapsedRealtime() + 10000;
        do {
            onMain(test, () -> found.set(tag != null ? root.findViewWithTag(tag) : described(root, description)));
            if (found.get() != null) return found.get();
            SystemClock.sleep(40);
        } while (SystemClock.elapsedRealtime() < limit);
        throw new IllegalStateException("Missing current logs control: " + (tag != null ? tag : description));
    }

    static String run(Instrumentation test) throws Exception {
        String app = test.getTargetContext().getPackageName();
        Activity activity = test.startActivitySync(new Intent().setClassName(app, "org.mcrf.client.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            View root = activity.getWindow().getDecorView();
            View navigation = await(test, root, null, "Логи");
            onMain(test, () -> check(navigation.performClick(), "Logs navigation did not handle a click"));
            ViewGroup tabs = (ViewGroup) await(test, root, "logs-mode", null);
            onMain(test, () -> check(tabs.getChildCount() == 3, "Logs tab count is incorrect"));
            onMain(test, () -> check(tabs.getChildAt(0).performClick(), "Journal tab unavailable"));
            Spinner filter = (Spinner) await(test, root, "logs-filter", null);
            ListView table = (ListView) await(test, root, "logs-table", null);
            onMain(test, () -> {
                Set<String> names = new HashSet<>();
                for (int i = 0; i < filter.getCount(); i++) names.add(String.valueOf(filter.getItemAtPosition(i)));
                check(names.containsAll(Set.of("Все события", "Проблемы", "Подключение", "Серверы и подписки",
                    "Система", "Anubis", "Движки", "SING-BOX", "XRAY")), "Expected journal filters are missing");
                View copy = root.findViewWithTag("logs-copy");
                View file = root.findViewWithTag("logs-share-file");
                check(copy != null && file != null && copy.getParent() == filter.getParent()
                    && file.getParent() == filter.getParent(), "Journal export controls moved from the filter");
                check(table.isShown(), "Journal table is not visible");
            });
            onMain(test, () -> check(tabs.getChildAt(1).performClick(), "Connections tab unavailable"));
            View connections = await(test, root, "logs-live", null);
            onMain(test, () -> check(connections.isShown() && !table.isShown(), "Connections and journal visibility mismatch"));
            onMain(test, () -> check(tabs.getChildAt(2).performClick(), "Statistics tab unavailable"));
            View statistics = await(test, root, "logs-statistics", null);
            onMain(test, () -> {
                check(statistics.isShown() && tabs.isShown(), "Statistics hid navigation tabs");
                check(!connections.isShown(), "Connections remained visible in statistics");
            });
            return "PASS journal filters and both exports, active connections, statistics and persistent tabs";
        } finally {
            onMain(test, activity::finish);
        }
    }
}
