import android.media.AudioManager;
import android.os.IBinder;

import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public class VolumeHoldDaemon {
    private static final int EV_KEY = 1;
    private static final int KEY_VOLUMEDOWN = 114;
    private static final int KEY_VOLUMEUP = 115;

    private static final long INITIAL_DELAY_MS = 380;
    private static final long REPEAT_INTERVAL_MS = 65;

    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor();
    private static ScheduledFuture<?> repeatTask = null;
    private static int activeCode = -1;

    private static Object audioService = null;
    private static Method adjustStreamVolumeMethod = null;

    public static void main(String[] args) {
        String devicePath = (args.length > 0) ? args[0] : "/dev/input/event4";
        initAudioService();
        System.out.println("VolumeHoldDaemon started watching " + devicePath);
        System.out.flush();

        byte[] buf = new byte[16]; // 32-bit struct input_event
        while (true) {
            try (FileInputStream fis = new FileInputStream(devicePath)) {
                while (true) {
                    int off = 0;
                    while (off < 16) {
                        int n = fis.read(buf, off, 16 - off);
                        if (n < 0) throw new RuntimeException("EOF");
                        off += n;
                    }
                    int type = (buf[8] & 0xFF) | ((buf[9] & 0xFF) << 8);
                    int code = (buf[10] & 0xFF) | ((buf[11] & 0xFF) << 8);
                    int value = (buf[12] & 0xFF)
                            | ((buf[13] & 0xFF) << 8)
                            | ((buf[14] & 0xFF) << 16)
                            | ((buf[15] & 0xFF) << 24);

                    if (type == EV_KEY && (code == KEY_VOLUMEDOWN || code == KEY_VOLUMEUP)) {
                        if (value == 1) {
                            startRepeat(code);
                        } else if (value == 0) {
                            stopRepeat();
                        }
                    }
                }
            } catch (Throwable t) {
                stopRepeat();
                try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
            }
        }
    }

    private static synchronized void startRepeat(int code) {
        if (activeCode == code) return;
        stopRepeat();
        activeCode = code;
        final int dir = (code == KEY_VOLUMEUP) ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER;
        repeatTask = SCHEDULER.scheduleAtFixedRate(() -> adjustVolume(dir),
                INITIAL_DELAY_MS, REPEAT_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private static synchronized void stopRepeat() {
        activeCode = -1;
        if (repeatTask != null) {
            repeatTask.cancel(false);
            repeatTask = null;
        }
    }

    private static void initAudioService() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "audio");
            Class<?> stub = Class.forName("android.media.IAudioService$Stub");
            audioService = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
            for (Method m : audioService.getClass().getMethods()) {
                if ("adjustStreamVolume".equals(m.getName())) {
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 4 && p[0] == int.class && p[1] == int.class
                            && p[2] == int.class && p[3] == String.class) {
                        adjustStreamVolumeMethod = m;
                        break;
                    }
                }
            }
            System.out.println("AudioService bound, adjustStreamVolume=" + (adjustStreamVolumeMethod != null));
            System.out.flush();
        } catch (Throwable t) {
            System.err.println("AudioService init failed: " + t);
        }
    }

    private static void adjustVolume(int direction) {
        try {
            if (audioService != null && adjustStreamVolumeMethod != null) {
                adjustStreamVolumeMethod.invoke(audioService,
                        AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI, "com.android.shell");
                return;
            }
        } catch (Throwable t) {
            System.err.println("adjustStreamVolume failed: " + t);
        }
        try {
            String adj = (direction == AudioManager.ADJUST_RAISE) ? "raise" : "lower";
            new ProcessBuilder("cmd", "media_session", "volume", "--adj", adj, "--stream", "3", "--show")
                    .start().waitFor();
        } catch (Throwable ignored) {}
    }
}
