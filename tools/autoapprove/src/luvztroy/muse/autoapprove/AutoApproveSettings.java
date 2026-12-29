package luvztroy.muse.autoapprove;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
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

import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Set;

/**
 * Per-kind auto-approve toggles, stored in SharedPreferences.
 *
 * Card kind comes from the approval item's kind enum wireValue, verified
 * against Muse 21.0.0.28.138 (LX/6mr field A01, enum LX/6nZ):
 * purchase_preapproval, browser_task_confirmation, browser_checkout,
 * stripe_link_checkout, shopify_checkout, flight_checkout,
 * reservation_checkout, car_rental_reservation, delivery_checkout,
 * outgoing_media, browser_action, network, device, connector, UNKNOWN.
 *
 * Checkout/purchase kinds need a wallet/payment selection argument the
 * watcher passes as null, so they are never auto-approved and are shown
 * disabled in the settings dialog instead of pretending a toggle works.
 * Credential-fill and editable-message cards likewise need a selection
 * or edited text; when they arrive as generic cards the decide call
 * carries nulls and the server leaves them for the user.
 *
 * Settings row: the v21 settings screen is obfuscated Compose with no
 * stable row hook, so init() registers lifecycle callbacks and, when
 * the visible accessibility tree shows several settings row labels,
 * injects one real Android row ("Auto-approve approvals") at the
 * bottom of the settings screen. Tapping it opens the toggle dialog.
 * This is an injected overlay row, not a native Compose row; it is
 * removed as soon as the settings labels are no longer visible.
 */
public final class AutoApproveSettings {
    private static final String TAG = "MuseAutoApprove";
    private static final String PREFS = "muse_auto_approve";
    private static final int ROW_ID = 0x6d757365; // "muse"

    // Toggleable kinds, in dialog order: {wireValue, label}
    static final String[][] KINDS = {
        {"network", "Network / site access"},
        {"connector", "Connector (email, share, schedule, exec)"},
        {"browser_action", "Browser action"},
        {"browser_task_confirmation", "Browser task confirmation"},
        {"device", "Device"},
        {"outgoing_media", "Outgoing media"},
        {"unknown", "Other / unknown"},
    };

    private static final Set<String> NEVER = new HashSet<>();
    static {
        NEVER.add("purchase_preapproval");
        NEVER.add("browser_checkout");
        NEVER.add("stripe_link_checkout");
        NEVER.add("shopify_checkout");
        NEVER.add("flight_checkout");
        NEVER.add("reservation_checkout");
        NEVER.add("car_rental_reservation");
        NEVER.add("delivery_checkout");
    }

    private static volatile Context appContext;
    private static WeakReference<Activity> currentActivity;
    private static volatile long lastSettingsSeenMs;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    private AutoApproveSettings() {
    }

    /** Called from AuraApplication.onCreate(). */
    public static void init(Context context) {
        try {
            appContext = context.getApplicationContext();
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
            Log.i(TAG, "auto-approve settings initialised");
        } catch (Throwable error) {
            Log.e(TAG, "auto-approve settings init failed: " + error);
        }
    }

    private static SharedPreferences prefs() {
        Context ctx = appContext;
        return ctx == null ? null : ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** True if cards of this wire kind may be auto-approved. */
    public static boolean isEnabled(String wireKind) {
        String kind = wireKind == null ? "unknown" : wireKind.toLowerCase(java.util.Locale.ROOT);
        if (NEVER.contains(kind)) return false;
        boolean known = false;
        for (String[] entry : KINDS) {
            if (entry[0].equals(kind)) { known = true; break; }
        }
        if (!known) kind = "unknown";
        SharedPreferences prefs = prefs();
        // Before init() runs there is no context; keep the historical
        // behaviour (auto-approve) rather than silently changing it.
        return prefs == null || prefs.getBoolean(kind, true);
    }

    public static boolean isNever(String wireKind) {
        return wireKind != null && NEVER.contains(wireKind.toLowerCase(java.util.Locale.ROOT));
    }

    private static void scheduleRowCheck() {
        HANDLER.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    updateRow();
                } catch (Throwable error) {
                    Log.e(TAG, "settings row check failed: " + error);
                }
                if (currentActivity != null && currentActivity.get() != null) {
                    HANDLER.postDelayed(this, 900L);
                }
            }
        }, 600L);
    }

    private static void updateRow() {
        Activity activity = currentActivity == null ? null : currentActivity.get();
        if (activity == null || activity.isFinishing()) return;
        View decor = activity.getWindow().getDecorView();
        View existing = decor.findViewById(ROW_ID);
        boolean detected = looksLikeSettings(decor);
        if (detected) lastSettingsSeenMs = System.currentTimeMillis();
        // Sticky for 12s after last detection: scrolling the settings
        // list moves the labels off screen, and removing the row then
        // made it effectively invisible (reported on 21.0.0.28.138).
        boolean inSettings = detected
                || (existing != null
                    && System.currentTimeMillis() - lastSettingsSeenMs < 12000L);
        if (inSettings && existing == null && decor instanceof ViewGroup) {
            Button row = new Button(activity);
            row.setId(ROW_ID);
            row.setText("Auto-approve approvals");
            row.setAllCaps(false);
            row.setTextSize(16f);
            row.setTextColor(0xFFFFFFFF);
            row.setBackgroundColor(0xFF1F6FEB);
            row.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            row.setPadding(48, 36, 48, 36);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            params.gravity = Gravity.BOTTOM;
            params.bottomMargin = 180;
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
            Log.i(TAG, "auto-approve settings row injected");
        } else if (!inSettings && existing != null && existing.getParent() instanceof ViewGroup) {
            ((ViewGroup) existing.getParent()).removeView(existing);
            Log.i(TAG, "auto-approve settings row removed");
        } else if (inSettings && existing != null) {
            existing.bringToFront();
        }
    }

    // Labels from the .28 settings navigation keys / string resources:
    // Permissions, Notifications, AppAppearance, Wallet, DataPrivacy,
    // ManageAccount, Model, Channels, Biometrics, DefaultAssistant,
    // HelpSupport, LegalSafety, Status, WhatsApp/Telegram/Messenger.
    // The old check needed 3 of only 7 labels visible at once, which
    // a scrollable settings list does not guarantee.
    private static final String[] SETTINGS_LABELS = {
        "Permissions", "Notifications", "Appearance", "Wallet",
        "Privacy", "Account", "Model", "Channels", "Biometrics",
        "Default assistant", "Help", "Legal", "Safety", "Status", "Help & support", "Legal info",
        "WhatsApp", "Telegram", "Messenger", "Subscription",
        "Connectors", "Devices", "Voice", "Language", "About"
    };

    static boolean isSettingsTextSet(Set<String> texts) {
        boolean hasTitle = false;
        int hits = 0;
        for (String text : texts) {
            if (text == null) continue;
            String trimmed = text.trim();
            if (trimmed.equals("Settings")) hasTitle = true;
        }
        for (String label : SETTINGS_LABELS) {
            for (String text : texts) {
                if (text != null && text.contains(label)
                        && !text.contains("Auto-approve")) { hits++; break; }
            }
        }
        return (hasTitle && hits >= 1) || hits >= 3;
    }

    private static boolean looksLikeSettings(View decor) {
        Set<String> texts = new HashSet<>();
        // decor.createAccessibilityNodeInfo() returns an unsealed node:
        // getChildCount()/getChild() on it throw "Cannot perform this
        // action on a not sealed instance" (verified in logcat on
        // 21.0.0.28.138), which killed every row check in 1.4.2 and
        // earlier. Compose semantics live behind each view's
        // AccessibilityNodeProvider; enumerating its virtual view ids
        // returns one node per semantics element, and each node's own
        // text/contentDescription are readable without traversing
        // children. Verified on the real patched app in CI emulator:
        // settings detected, row injected, row visible in screenshot.
        collectProviderTexts(decor, texts, 0);
        collectViewTexts(decor, texts, 0);
        return isSettingsTextSet(texts);
    }

    private static void collectViewTexts(View view, Set<String> out, int depth) {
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

    private static void collectProviderTexts(View view, Set<String> out, int depth) {
        if (view == null || depth > 24 || out.size() > 400) return;
        try {
            AccessibilityNodeProvider provider = view.getAccessibilityNodeProvider();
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
        final SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String[] labels = new String[KINDS.length + 1];
        final boolean[] checked = new boolean[KINDS.length + 1];
        for (int i = 0; i < KINDS.length; i++) {
            labels[i] = KINDS[i][1];
            checked[i] = prefs.getBoolean(KINDS[i][0], true);
        }
        labels[KINDS.length] = "Checkout / purchase (not auto-approvable)";
        checked[KINDS.length] = false;
        new AlertDialog.Builder(activity)
                .setTitle("Auto-approve approvals")
                .setMultiChoiceItems(labels, checked,
                        new DialogInterface.OnMultiChoiceClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which, boolean isChecked) {
                                if (which >= KINDS.length) {
                                    // Honest disabled row: never auto-approved.
                                    ((AlertDialog) dialog).getListView().setItemChecked(which, false);
                                    return;
                                }
                                prefs.edit().putBoolean(KINDS[which][0], isChecked).apply();
                                Log.i(TAG, "auto-approve toggle " + KINDS[which][0] + "=" + isChecked);
                            }
                        })
                .setPositiveButton("Done", null)
                .show();
    }
}
