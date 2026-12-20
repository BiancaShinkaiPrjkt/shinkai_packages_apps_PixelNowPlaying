package com.google.android.apps.pixel.nowplaying.port;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Injects a native Material 3 Expressive card at the bottom of Pixel Now Playing's
 * SettingsActivity providing lock screen controls ("Show identify button on lock screen" and
 * "Auto-identify on lock screen") synced directly to SystemUI's NowPlayingController.
 */
final class LockScreenSettingsOverlay {
    private static final String SETTINGS_ACTIVITY_CLASS =
            "com.google.android.apps.pixel.nowplaying.settings.SettingsActivity";
    private static final String OVERLAY_TAG = "now_playing_lockscreen_toggles_card";

    static void attachIfSettingsActivity(Activity activity) {
        if (activity == null) return;
        if (!SETTINGS_ACTIVITY_CLASS.equals(activity.getClass().getName())) return;
        activity.runOnUiThread(() -> attachInternal(activity));
    }

    private static void attachInternal(Activity activity) {
        try {
            View content = activity.findViewById(android.R.id.content);
            if (!(content instanceof FrameLayout)) return;
            FrameLayout root = (FrameLayout) content;

            View existing = root.findViewWithTag(OVERLAY_TAG);
            if (existing != null) {
                refreshSwitchStates(activity, existing);
                return;
            }

            Context ctx = activity;
            float density = ctx.getResources().getDisplayMetrics().density;
            int nightMode = ctx.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK;
            boolean isDark = nightMode == Configuration.UI_MODE_NIGHT_YES;

            int cardBg = isDark ? Color.parseColor("#1D221D") : Color.parseColor("#EAEFEA");
            int dividerColor = isDark ? Color.parseColor("#2B312B") : Color.parseColor("#D6DDD6");
            int titleColor = isDark ? Color.parseColor("#E8ECE8") : Color.parseColor("#191D19");
            int subColor = isDark ? Color.parseColor("#A0A8A0") : Color.parseColor("#575E57");

            LinearLayout card = new LinearLayout(ctx);
            card.setTag(OVERLAY_TAG);
            card.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(dp(density, 24));
            bg.setColor(cardBg);
            card.setBackground(bg);
            card.setElevation(dp(density, 2));

            StandaloneNowPlayingEngine engine = StandaloneNowPlayingEngine.getInstance(ctx);

            Switch lockscreenBtnSwitch = addToggleRow(
                    ctx,
                    card,
                    density,
                    "Show identify button on lock screen",
                    "Tap the icon on the lock screen to identify music",
                    titleColor,
                    subColor,
                    engine.isLockscreenButtonEnabled(),
                    checked -> engine.setLockscreenButtonEnabled(checked));
            lockscreenBtnSwitch.setTag("sw_lockscreen_btn");

            View divider = new View(ctx);
            divider.setBackgroundColor(dividerColor);
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(density, 1)));
            divLp.setMarginStart(dp(density, 20));
            divLp.setMarginEnd(dp(density, 20));
            card.addView(divider, divLp);

            Switch autoDetectSwitch = addToggleRow(
                    ctx,
                    card,
                    density,
                    "Auto-identify on lock screen",
                    "Automatically identify songs on lock screen & screen off",
                    titleColor,
                    subColor,
                    engine.isAutoDetectEnabled(),
                    checked -> engine.setAutoDetectEnabled(checked));
            autoDetectSwitch.setTag("sw_auto_detect");

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM);
            lp.setMarginStart(dp(density, 16));
            lp.setMarginEnd(dp(density, 16));
            lp.bottomMargin = dp(density, 28);
            root.addView(card, lp);

            card.setOnApplyWindowInsetsListener((v, insets) -> {
                int navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                FrameLayout.LayoutParams cur = (FrameLayout.LayoutParams) v.getLayoutParams();
                cur.bottomMargin = navBottom + dp(density, 16);
                v.setLayoutParams(cur);
                return insets;
            });
            card.requestApplyInsets();
        } catch (Throwable ignored) {
        }
    }

    private static void refreshSwitchStates(Activity activity, View card) {
        try {
            StandaloneNowPlayingEngine engine = StandaloneNowPlayingEngine.getInstance(activity);
            View sw1 = card.findViewWithTag("sw_lockscreen_btn");
            if (sw1 instanceof Switch) {
                ((Switch) sw1).setChecked(engine.isLockscreenButtonEnabled());
            }
            View sw2 = card.findViewWithTag("sw_auto_detect");
            if (sw2 instanceof Switch) {
                ((Switch) sw2).setChecked(engine.isAutoDetectEnabled());
            }
        } catch (Throwable ignored) {
        }
    }

    private interface OnToggleListener {
        void onToggled(boolean checked);
    }

    private static Switch addToggleRow(
            Context ctx,
            LinearLayout parent,
            float density,
            String title,
            String summary,
            int titleColor,
            int subColor,
            boolean initialChecked,
            OnToggleListener listener) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(density, 20), dp(density, 14), dp(density, 16), dp(density, 14));

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(ctx);
        titleView.setText(title);
        titleView.setTextColor(titleColor);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textCol.addView(titleView);

        TextView subView = new TextView(ctx);
        subView.setText(summary);
        subView.setTextColor(subColor);
        subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        subView.setPadding(0, dp(density, 2), 0, 0);
        textCol.addView(subView);

        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textLp.setMarginEnd(dp(density, 12));
        row.addView(textCol, textLp);

        Switch sw = new Switch(ctx);
        sw.setChecked(initialChecked);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (buttonView.isPressed()) {
                listener.onToggled(isChecked);
            }
        });
        row.addView(sw);

        row.setOnClickListener(v -> {
            boolean next = !sw.isChecked();
            sw.setChecked(next);
            listener.onToggled(next);
        });

        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sw;
    }

    private static int dp(float density, int value) {
        return Math.round(value * density);
    }
}
