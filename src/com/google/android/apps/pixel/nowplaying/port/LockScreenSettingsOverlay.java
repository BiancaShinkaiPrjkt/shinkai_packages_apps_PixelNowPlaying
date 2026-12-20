package com.google.android.apps.pixel.nowplaying.port;

import android.content.Context;

/**
 * Bridges native SwitchPreferenceCompat items ("now_playing_lockscreen_button" and
 * "now_playing_auto_detect") in Pixel Now Playing's SettingsActivity directly to SystemUI's
 * NowPlayingController.
 */
public final class LockScreenSettingsOverlay {
    private static final String KEY_LOCKSCREEN_BUTTON = "now_playing_lockscreen_button";
    private static final String KEY_AUTO_DETECT = "now_playing_auto_detect";

    /** Returns 1 if checked, 0 if unchecked, or -1 if this key is not managed by us. */
    public static int getInitialState(Context context, String key) {
        if (context == null || key == null) return -1;
        if (KEY_LOCKSCREEN_BUTTON.equals(key)) {
            return StandaloneNowPlayingEngine.getInstance(context).isLockscreenButtonEnabled() ? 1 : 0;
        }
        if (KEY_AUTO_DETECT.equals(key)) {
            return StandaloneNowPlayingEngine.getInstance(context).isAutoDetectEnabled() ? 1 : 0;
        }
        return -1;
    }

    public static void onPreferenceChanged(Context context, String key, boolean checked) {
        if (context == null || key == null) return;
        if (KEY_LOCKSCREEN_BUTTON.equals(key)) {
            StandaloneNowPlayingEngine.getInstance(context).setLockscreenButtonEnabled(checked);
        } else if (KEY_AUTO_DETECT.equals(key)) {
            StandaloneNowPlayingEngine.getInstance(context).setAutoDetectEnabled(checked);
        }
    }
}
