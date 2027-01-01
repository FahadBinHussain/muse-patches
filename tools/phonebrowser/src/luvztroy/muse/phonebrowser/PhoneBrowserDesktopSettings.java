package luvztroy.muse.phonebrowser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Set;

/**
 * User side of the desktop mode toggle (bundle 1.4.19).
 *
 * Same proven settings-row route as AutoApproveSettings: the v21
 * settings screen is obfuscated Compose with no stable row hook, so
 * lifecycle callbacks watch for settings labels in the visible
 * accessibility tree (virtual view id enumeration; the decor node
 * is unsealed and child traversal throws) and inject one real
 * Android row, "Phone browser desktop mode: On/Off", stacked above
 * the auto-approve row. Tapping it opens an On/Off dialog writing
 * the SharedPreferences user preference. The agent per-target
 * override (marker URL, PhoneBrowserDesktopMode) is separate and
 * never writes this preference.
 */
public final class PhoneBrowserDesktopSettings {
    private static final String TAG = "MusePhoneBrowser";
    private static final int ROW_ID = 0x6d757364; // "musd"

    private static volatile boolean initialised;
    private static WeakReference<Activity> currentActivity;
    private static volatile long lastSettingsSeenMs;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    private PhoneBrowserDesktopSettings() {
    }

    /** Called from AuraApplication.onCreate(). */
    public static void init(Context context) {
        try {
            PhoneBrowserDesktopMode.setAppContext(context);
            PhoneBrowserSession.init(context);
            if (initialised) return;
            initialised = true;
            if (context instanceof Application) {
                ((Application) context).registerActivityLifecycleCallbacks(
                        new Application.ActivityLifecycleCallbacks() {
                            @Override public void onActivityCreated(Activity a, Bundle b) { }
                            @Override public void onActivityStarted(Activity a) { }
                            @Override public void onActivityResumed(Activity a) {
                                currentActivity = new WeakReference<>(a);
                                scheduleRowCheck();
                            }
                            @Override public void onActivityPaused(Activity a) { }
                            @Override public void onActivityStopped(Activity a) { }
                            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
                            @Override public void onActivityDestroyed(Activity a) { }
                        });
            }
            Log.i(TAG, "desktop mode settings initialised userToggle="
                    + PhoneBrowserDesktopMode.userDesktopEnabled(context));
        } catch (Throwable error) {
            Log.e(TAG, "desktop mode settings init failed: " + error);
        }
    }

    private static void scheduleRowCheck() {
        HANDLER.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    updateRow();
                } catch (Throwable error) {
                    Log.e(TAG, "desktop mode settings row check failed: "
                            + error);
                }
                if (currentActivity != null && currentActivity.get() != null) {
                    HANDLER.postDelayed(this, 900L);
                }
            }
        }, 600L);
    }

    private static String rowText(Context context) {
        return "Phone browser desktop mode: "
                + (PhoneBrowserDesktopMode.userDesktopEnabled(context)
                        ? "On" : "Off");
    }

    private static void updateRow() {
        Activity activity = currentActivity == null ? null : currentActivity.get();
        if (activity == null || activity.isFinishing()) return;
        View decor = activity.getWindow().getDecorView();
        View existing = decor.findViewById(ROW_ID);
        boolean detected = looksLikeSettings(decor);
        if (detected) lastSettingsSeenMs = System.currentTimeMillis();
        boolean inSettings = detected
                || (existing != null
                    && System.currentTimeMillis() - lastSettingsSeenMs < 12000L);
        if (inSettings && existing == null && decor instanceof ViewGroup) {
            Button row = new Button(activity);
            row.setId(ROW_ID);
            row.setText(rowText(activity));
            row.setAllCaps(false);
            row.setTextSize(16f);
            row.setTextColor(0xFFFFFFFF);
            row.setBackgroundColor(0xFF8250DF);
            row.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            row.setPadding(48, 36, 48, 36);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            params.gravity = Gravity.BOTTOM;
            // Above the auto-approve row (bottomMargin 180).
            params.bottomMargin = 360;
            params.leftMargin = 32;
            params.rightMargin = 32;
            row.setLayoutParams(params);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showDialog(activity);
                }
            });
            ((ViewGroup) decor).addView(row);
            row.bringToFront();
            Log.i(TAG, "desktop mode settings row injected");
        } else if (!inSettings && existing != null
                && existing.getParent() instanceof ViewGroup) {
            ((ViewGroup) existing.getParent()).removeView(existing);
            Log.i(TAG, "desktop mode settings row removed");
        } else if (inSettings && existing instanceof Button) {
            ((Button) existing).setText(rowText(activity));
            existing.bringToFront();
        }
    }

    private static final String[] SETTINGS_LABELS = {
        "Permissions", "Notifications", "Appearance", "Wallet",
        "Privacy", "Account", "Model", "Channels", "Biometrics",
        "Default assistant", "Help", "Legal", "Safety", "Status",
        "Help & support", "Legal info",
        "WhatsApp", "Telegram", "Messenger", "Subscription",
        "Connectors", "Devices", "Voice", "Language", "About"
    };

    static boolean isSettingsTextSet(Set<String> texts) {
        boolean hasTitle = false;
        int hits = 0;
        for (String text : texts) {
            if (text != null && text.trim().equals("Settings")) {
                hasTitle = true;
            }
        }
        for (String label : SETTINGS_LABELS) {
            for (String text : texts) {
                if (text != null && text.contains(label)
                        && !text.contains("desktop mode")
                        && !text.contains("Auto-approve")) {
                    hits++;
                    break;
                }
            }
        }
        return (hasTitle && hits >= 1) || hits >= 3;
    }

    private static boolean looksLikeSettings(View decor) {
        Set<String> texts = new HashSet<>();
        collectProviderTexts(decor, texts, 0);
        collectViewTexts(decor, texts, 0);
        return isSettingsTextSet(texts);
    }

    private static void collectViewTexts(View view, Set<String> out,
                                         int depth) {
        if (view == null || depth > 24 || out.size() > 400) return;
        if (view instanceof android.widget.TextView) {
            CharSequence text = ((android.widget.TextView) view).getText();
            if (text != null) out.add(text.toString());
        }
        CharSequence desc = view.getContentDescription();
        if (desc != null) out.add(desc.toString());
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectViewTexts(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static void collectProviderTexts(View view, Set<String> out,
                                             int depth) {
        if (view == null || depth > 24 || out.size() > 400) return;
        try {
            AccessibilityNodeProvider provider =
                    view.getAccessibilityNodeProvider();
            if (provider != null) {
                for (int vid = 0; vid < 800; vid++) {
                    AccessibilityNodeInfo node = null;
                    try {
                        node = provider.createAccessibilityNodeInfo(vid);
                    } catch (Throwable ignored) { }
                    if (node == null) continue;
                    try {
                        CharSequence text = node.getText();
                        if (text != null) out.add(text.toString());
                        CharSequence desc = node.getContentDescription();
                        if (desc != null) out.add(desc.toString());
                    } catch (Throwable ignored) { }
                    try { node.recycle(); } catch (Throwable ignored) { }
                }
            }
        } catch (Throwable ignored) {
            // One provider failing must not kill the settings check.
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectProviderTexts(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    public static void showDialog(final Activity activity) {
        final boolean current =
                PhoneBrowserDesktopMode.userDesktopEnabled(activity);
        new AlertDialog.Builder(activity)
                .setTitle("Phone browser desktop mode")
                .setMessage("Desktop user agent and 1280x800 viewport in "
                        + "the phone browser, for sites that block mobile "
                        + "browsers (for example Messenger). Applies from "
                        + "the next page navigation. Agents can override "
                        + "per browser task without changing this setting.")
                .setSingleChoiceItems(
                        new String[] {"On", "Off"}, current ? 0 : 1,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog,
                                                int which) {
                                boolean enabled = which == 0;
                                PhoneBrowserDesktopMode
                                        .setUserDesktopEnabled(activity,
                                                enabled);
                                Toast.makeText(activity,
                                        "Desktop mode " + (enabled
                                                ? "On" : "Off")
                                                + " from next navigation",
                                        Toast.LENGTH_SHORT).show();
                                dialog.dismiss();
                            }
                        })
                .setNegativeButton("Cancel", null)
                .show();
    }
}
