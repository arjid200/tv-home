package com.mihir.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityEvent;

public class RemoteKeyService extends AccessibilityService {
    private static final String TAG = "RemoteKeyService";
    private static final long VOLUME_REPEAT_INTERVAL_MS = 60L;

    private long lastTriggerTime = 0;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int activeVolumeKey = -1;

    private final Runnable volumeRepeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (activeVolumeKey != KeyEvent.KEYCODE_VOLUME_DOWN
                    && activeVolumeKey != KeyEvent.KEYCODE_VOLUME_UP) {
                return;
            }
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int direction = (activeVolumeKey == KeyEvent.KEYCODE_VOLUME_UP)
                        ? AudioManager.ADJUST_RAISE
                        : AudioManager.ADJUST_LOWER;
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI);
            }
            handler.postDelayed(this, VOLUME_REPEAT_INTERVAL_MS);
        }
    };

    private void startVolumeRepeat(int keyCode) {
        if (activeVolumeKey == keyCode) return;
        stopVolumeRepeat();
        activeVolumeKey = keyCode;
        long repeatTimeout = ViewConfiguration.getKeyRepeatTimeout();
        handler.postDelayed(volumeRepeatRunnable, repeatTimeout);
    }

    private void stopVolumeRepeat() {
        activeVolumeKey = -1;
        handler.removeCallbacks(volumeRepeatRunnable);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        LocalAdbStarter.ensureVolumeDaemonAsync(this);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {
        stopVolumeRepeat();
    }

    @Override
    public void onDestroy() {
        stopVolumeRepeat();
        super.onDestroy();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        int action = event.getAction();

        // Fallback Volume Up / Volume Down hold-to-slide repeat if Accessibility receives it
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    startVolumeRepeat(code);
                } else {
                    stopVolumeRepeat();
                }
            } else if (action == KeyEvent.ACTION_UP) {
                stopVolumeRepeat();
            }
            return false;
        }

        if (action == KeyEvent.ACTION_DOWN) {
            long now = System.currentTimeMillis();

            // Settings button (Sony remote gear icon / KEYCODE_SETTINGS / QUICK_SETTINGS / BUTTON_10)
            if (code == KeyEvent.KEYCODE_SETTINGS 
                    || code == 176 
                    || code == 197 /* KEYCODE_BUTTON_10 on Sony SmartUI */
                    || code == 312 /* KEYCODE_QUICK_SETTINGS */
                    || code == KeyEvent.KEYCODE_MENU) {
                if (now - lastTriggerTime < 500) return true;
                lastTriggerTime = now;
                Log.i(TAG, "Opening settings from key: " + code);
                Intent s = new Intent(Settings.ACTION_SETTINGS);
                s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(s);
                return true;
            }

            // Dedicated YouTube button (Sony remote maps to 201 [BUTTON_14] or 172 [GUIDE])
            if (code == 201 /* KEYCODE_BUTTON_14 */ 
                    || code == KeyEvent.KEYCODE_GUIDE 
                    || code == 172) {
                if (now - lastTriggerTime < 500) return true;
                lastTriggerTime = now;
                Log.i(TAG, "Launching YouTube from key: " + code);
                launchPackage("com.google.android.youtube.tv");
                return true;
            }

            // Dedicated Netflix button (Sony remote maps to 190 [BUTTON_3])
            if (code == 190 /* KEYCODE_BUTTON_3 */) {
                if (now - lastTriggerTime < 500) return true;
                lastTriggerTime = now;
                Log.i(TAG, "Launching Netflix from key: " + code);
                launchPackage("com.netflix.ninja");
                return true;
            }

            // Dedicated Prime Video button (Sony remote maps to 188 [BUTTON_1])
            if (code == 188 /* KEYCODE_BUTTON_1 */) {
                if (now - lastTriggerTime < 500) return true;
                lastTriggerTime = now;
                Log.i(TAG, "Launching Prime Video from key: " + code);
                launchPackage("com.amazon.amazonvideo.livingroom");
                return true;
            }

            // Dedicated Sony Pictures Core button (maps to 245)
            if (code == 245) {
                if (now - lastTriggerTime < 500) return true;
                lastTriggerTime = now;
                Log.i(TAG, "Launching Sony Pictures Core from key: " + code);
                launchPackage("com.sonypicturescore");
                return true;
            }

            // Dedicated Disney+ / Hotstar button (maps to 196 [BUTTON_9] or 3005)
            if (code == 196 || code == 3005) {
                if (now - lastTriggerTime < 500) return true;
                lastTriggerTime = now;
                Log.i(TAG, "Launching Disney+/Hotstar from key: " + code);
                if (!launchPackage("in.startv.hotstar")) {
                    launchPackage("com.disney.disneyplus");
                }
                return true;
            }

            // Dedicated YouTube Music button (maps to 202 [BUTTON_15])
            if (code == 202 /* KEYCODE_BUTTON_15 */) {
                if (now - lastTriggerTime < 500) return true;
                lastTriggerTime = now;
                Log.i(TAG, "Launching YouTube Music from key: " + code);
                launchPackage("com.google.android.youtube.tvmusic");
                return true;
            }
        }
        return super.onKeyEvent(event);
    }

    private boolean launchPackage(String pkg) {
        try {
            Intent intent = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
            if (intent == null) intent = getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                return true;
            } else {
                Log.w(TAG, "No launch intent found for " + pkg);
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to launch " + pkg + ": " + t.getMessage());
        }
        return false;
    }
}
