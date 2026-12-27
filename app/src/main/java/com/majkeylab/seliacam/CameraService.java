package com.majkeylab.seliacam;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CameraService extends Service {
    private static final String CHANNEL = "camera";
    private static final int NOTICE = 10;
    static volatile CameraService instance;
    static volatile int lastError;
    static volatile Capture.Preview preview;
    private SharedPreferences prefs;
    private volatile Link link;
    private volatile Capture capture;
    // Keep only the timeline across reconnects within this service. Never retain frames.
    private volatile Reaction replacement;
    private volatile Closeable peer;
    private volatile Settings settings;
    volatile int state = R.string.starting;
    volatile int width, height, fps, kbps;
    volatile boolean hasFlash, effects;
    volatile String address = "";
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("settings", 0);
        NameSocket.acquire(prefs);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, getString(R.string.channel),
                    NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    private Notification notice() {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, CameraService.class).setAction("stop"), flags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return builder.setSmallIcon(R.drawable.ic_camera).setContentTitle(getString(R.string.app_name))
                .setContentText(getString(state)).setContentIntent(open).setOngoing(true)
                .setOnlyAlertOnce(true).addAction(R.drawable.ic_stop, getString(R.string.stop), stop).build();
    }

    private void status(int message) {
        main.post(() -> {
            if (instance != this || state == message) return;
            state = message;
            ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(NOTICE, notice());
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || "stop".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (instance != this) {
            lastError = 0;
            instance = this;
            settings = new Settings(prefs);
            foreground();
            listen();
        }
        return START_NOT_STICKY;
    }

    private void foreground() {
        if (Build.VERSION.SDK_INT >= 30) {
            int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            if (settings.mic) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            startForeground(NOTICE, notice(), types);
        } else startForeground(NOTICE, notice());
    }

    String manualCode() { return link == null ? null : link.manualCode(); }

    private void listen() {
        status(R.string.starting);
        address = "";
        class Events implements Link.Handler {
            @Override public void waiting(String ip) {
                if (link != current) return;
                address = ip;
                status(R.string.waiting);
            }
            @Override public void serve(Closeable socket, InputStream input, DataOutputStream output) {
                stream(current, socket, input, output);
            }
            @Override public void failed(boolean wifi) {
                main.post(() -> {
                    if (link != current) return;
                    lastError = wifi ? R.string.wifi_error : R.string.usb_error;
                    stopSelf();
                });
            }
            final Link current = new Link(CameraService.this, prefs.getInt("mode", 0) != 0,
                    prefs.getInt("mode", 0) == 2, this);
        }
        link = new Events().current;
        link.start();
    }

    void update(String key) {
        if ("motion".equals(key) || "motionEnabled".equals(key)) {
            Capture current = capture;
            if (current != null) current.updateMotion();
            return;
        }
        if (Look.KEY.equals(key)) {
            Capture current = capture;
            if (current != null) current.updateLook();
            return;
        }
        settings = new Settings(prefs);
        if (key.equals("mic") || key.equals("reset")) foreground();
        if (key.equals("mode") || key.equals("reset")) {
            Link old = link;
            link = null;
            old.close();
            listen();
        } else if (key.equals("camera") || key.equals("width") || key.equals("fps") || key.equals("mic")) {
            Link.release(peer);
        } else {
            Capture current = capture;
            if (current != null) current.update(settings);
        }
    }

    static Renderer liveRenderer() {
        CameraService service = instance;
        Capture current = service == null || service.state != R.string.live ? null : service.capture;
        return current == null ? null : current.renderer();
    }

    static boolean play(Motion.Trigger trigger, Motion.Effect effect) {
        Renderer renderer = liveRenderer();
        if (renderer == null) {
            CameraService service = instance;
            if (effect != Motion.Effect.OFF || service == null || service.capture != null
                    || service.replacement == null) return false;
            service.replacement = null;
            return true;
        }
        renderer.play(trigger, effect);
        return true;
    }

    static boolean motionError() {
        Renderer renderer = liveRenderer();
        return renderer != null && renderer.motionError();
    }

    static Motion.Trigger lastTrigger() {
        Renderer renderer = liveRenderer();
        return renderer == null ? null : renderer.lastTrigger();
    }

    static void setPreview(Capture.Preview surface) {
        preview = surface;
        CameraService service = instance;
        Capture current = service == null ? null : service.capture;
        if (current != null) current.preview(surface);
    }

    // Only one authenticated consumer owns the camera, including across mode changes.
    private synchronized void stream(Link owner, Closeable socket, InputStream input, DataOutputStream output) {
        if (owner != link) return;
        peer = socket;
        PowerManager.WakeLock wake = ((PowerManager)getSystemService(POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Lensvia:stream");
        AtomicBoolean failed = new AtomicBoolean();
        Microphone mic = null;
        // A 20 ms PCM packet fits here. Larger, already assembled video packets
        // pass through the buffer in a single write.
        DataOutputStream packets = new DataOutputStream(new BufferedOutputStream(output, 2048));
        fps = kbps = 0;
        width = height = 0;
        try {
            wake.setReferenceCounted(false);
            wake.acquire(60_000L);
            long renew = SystemClock.elapsedRealtime() + 30_000L;
            status(R.string.connecting);
            capture = new Capture(this, settings, prefs, new Capture.Listener() {
                boolean live;
                @Override public void ready(int w, int h, boolean flash, boolean filtered) {
                    hasFlash = flash;
                    effects = filtered;
                    width = w;
                    height = h;
                }
                @Override public boolean frame(CaptureAvc.Packet packet, long pts) {
                    Settings s = settings;
                    synchronized (packets) {
                        if (!packet.send(packets, pts, s.rotation / 90 | (s.mirror ? 4 : 0))) return false;
                    }
                    if (!live && owner == link) {
                        live = true;
                        status(R.string.live);
                    }
                    return true;
                }
                @Override public void measured(int frames, int rate) {
                    if (socket != peer) return;
                    fps = frames;
                    kbps = rate;
                }
                @Override public void reconnect() { Link.release(socket); }
                @Override public void error(String message) {
                    failed.set(true);
                    Link.release(socket);
                }
            });
            if (replacement != null && replacement.expired(SystemClock.elapsedRealtime())) replacement = null;
            capture.start(replacement);
            if (settings.mic) {
                mic = new Microphone(new Microphone.Listener() {
                    public void pcm(byte[] data, int length) throws IOException {
                        synchronized (packets) {
                            packets.writeInt(-length);
                            packets.writeLong(0);
                            packets.writeByte(0);
                            packets.write(data, 0, length);
                            packets.flush();
                        }
                    }
                    public void error() { micError = true; }
                });
                micError = false;
                mic.start();
            }
            capture.preview(preview);
            while (input.read() == 1) {
                if (SystemClock.elapsedRealtime() > renew) {
                    wake.acquire(60_000L);
                    renew = SystemClock.elapsedRealtime() + 30_000L;
                }
            }
        } catch (IOException disconnected) {
            // Expected on disconnect or reconfiguration.
        } catch (Exception unavailable) {
            failed.set(true);
        } finally {
            try {
                Link.release(socket);
                if (mic != null) mic.close();
                peer = null;
                Capture current = capture;
                // Clear can run as soon as capture becomes null, even while close is waiting.
                if (current != null) replacement = current.replacement();
                capture = null;
                if (current != null) current.close();
            } finally { if (wake.isHeld()) wake.release(); }
            if (owner == link) status(failed.get() ? R.string.camera_error : R.string.waiting);
        }
    }

    volatile boolean micError;

    @Override public void onDestroy() {
        NameSocket.release();
        instance = null;
        Link current = link;
        link = null;
        if (current != null) current.close();
        stopForeground(true);
        super.onDestroy();
    }
}
