package org.mcrf.client;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.concurrent.atomic.AtomicBoolean;

/** Verifies navigation and overlay behavior in the current minified interface. */
final class ReleaseCurrentUiChecks {
    private static final String HOME = "Главная";
    private static final String ROUTES = "Маршрутизация";
    private static final String SETTINGS = "Настройки";
    private static final String VPN_SETTINGS = "VPN и прокси";

    private final Instrumentation test;
    private final View root;

    ReleaseCurrentUiChecks(Instrumentation test, Activity activity) {
        this.test = test;
        root = activity.getWindow().getDecorView();
    }

    static String run(Instrumentation test, String mode) throws Exception {
        Activity activity = test.startActivitySync(test.getTargetContext().getPackageManager()
            .getLaunchIntentForPackage(test.getTargetContext().getPackageName()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            ReleaseCurrentUiChecks ui = new ReleaseCurrentUiChecks(test, activity);
            switch (mode) {
                case "settings-pages": return ui.settings();
                case "edge-ui": return ui.edge();
                case "home-ui": return ui.home();
                default: throw new IllegalArgumentException(mode);
            }
        } finally {
            ReleaseHomeV2Checks.main(test, activity::finish);
        }
    }

    void navigate(String page) throws Exception {
        act("nav-" + (HOME.equals(page) ? "Подключения" : page), false);
        await("screen-" + page);
    }

    void await(String tag) throws Exception {
        waitFor(tag, () -> {
            View view = root.findViewWithTag(tag);
            return view != null && view.isShown() && view.getWidth() > 0;
        });
    }

    void act(String tag, boolean hold) throws Exception {
        await(tag);
        ReleaseHomeV2Checks.main(test, () -> {
            View view = root.findViewWithTag(tag);
            ReleaseHomeV2Checks.check(view != null && (hold ? view.performLongClick() : view.performClick()),
                "Action was not handled: " + tag);
        });
    }

    private void waitFor(String description, java.util.function.BooleanSupplier ready) throws Exception {
        AtomicBoolean found = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 8000;
        do {
            ReleaseHomeV2Checks.main(test, () -> found.set(ready.getAsBoolean()));
            if (found.get()) return;
            SystemClock.sleep(40);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new IllegalStateException("Missing or not displayed: " + description);
    }

    private String settings() throws Exception {
        navigate(SETTINGS);
        // Opening Autodeploy can migrate its encrypted draft workspace.
        await("settings-page-Автодеплой");
        for (String page : new String[]{"Оформление", "Обновления и движки", VPN_SETTINGS}) {
            act("settings-page-" + page, false);
            await("screen-" + page);
            if (VPN_SETTINGS.equals(page)) {
                act("vpn-dns-settings", false);
                await("screen-Настройки DNS");
                act("settings-section-back", false);
                await("screen-" + VPN_SETTINGS);
            }
            act("settings-section-back", false);
            await("screen-" + SETTINGS);
        }
        await("settings-search");
        return "PASS settings sections, nested VPN DNS and parent navigation";
    }

    private String home() throws Exception {
        navigate(HOME);
        await("vpn-connection-card");
        await("connection-edge");
        boolean wasCollapsed = collapsed();
        if (wasCollapsed) act("edge-restore", false);
        try {
            for (String action : new String[]{"clipboard", "ping", "refresh"}) await("edge-action-" + action);
            act("edge-action-clipboard", true);
            long deadline = SystemClock.elapsedRealtime() + 8000;
            boolean menuShown = false;
            UiAutomation automation = test.getUiAutomation();
            do {
                AccessibilityNodeInfo dialog = automation.getRootInActiveWindow();
                menuShown = hasText(dialog, "Сканировать QR-код") && hasText(dialog, "Ввести вручную");
                if (!menuShown) SystemClock.sleep(40);
            } while (!menuShown && SystemClock.elapsedRealtime() < deadline);
            ReleaseHomeV2Checks.check(menuShown, "QR and manual import menu missing");
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            return "PASS VPN card, sidebar shortcuts and long-press QR/manual import menu";
        } finally {
            if (wasCollapsed) act("edge-hide", false);
        }
    }

    private boolean hasText(AccessibilityNodeInfo node, String label) {
        if (node == null) return false;
        if (label.equals(String.valueOf(node.getText()))) return true;
        for (int i = 0; i < node.getChildCount(); i++) {
            if (hasText(node.getChild(i), label)) return true;
        }
        return false;
    }

    private boolean collapsed() throws Exception {
        AtomicBoolean value = new AtomicBoolean();
        ReleaseHomeV2Checks.main(test, () -> {
            View handle = root.findViewWithTag("edge-restore");
            value.set(handle != null && handle.isShown());
        });
        return value.get();
    }

    private void checkOverlay() throws Exception {
        await("connection-edge");
        ReleaseHomeV2Checks.main(test, () -> {
            View edge = root.findViewWithTag("connection-edge");
            ViewGroup host = (ViewGroup) edge.getParent();
            View page = host.getChildAt(0);
            FrameLayout.LayoutParams layout = (FrameLayout.LayoutParams) page.getLayoutParams();
            ReleaseHomeV2Checks.check(layout.leftMargin == 0 && layout.rightMargin == 0,
                "Sidebar reserved a margin on the active page");
            ReleaseHomeV2Checks.check(host.indexOfChild(edge) > host.indexOfChild(page) && edge.getZ() >= page.getZ(),
                "Sidebar must draw above the active page");
        });
    }

    private String edge() throws Exception {
        navigate(HOME);
        await("connection-edge");
        boolean wasCollapsed = collapsed();
        try {
            if (wasCollapsed) act("edge-restore", false);
            checkOverlay();
            act("edge-hide", false);
            await("edge-restore");
            checkOverlay();
            act("edge-restore", false);
            for (String page : new String[]{ROUTES, "Логи", SETTINGS, HOME}) {
                navigate(page);
                checkOverlay();
            }
            return "PASS expanded and collapsed sidebar overlays all primary pages";
        } finally {
            if (wasCollapsed && !collapsed()) act("edge-hide", false);
        }
    }
}

