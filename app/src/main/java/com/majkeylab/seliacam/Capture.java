package com.majkeylab.seliacam;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

import static android.hardware.camera2.CameraCharacteristics.*;
import static android.hardware.camera2.CaptureRequest.*;

/** One connection. Camera, encoder and settings callbacks share a single looper. */
final class Capture implements AutoCloseable {
    interface Listener {
        boolean frame(CaptureAvc.Packet packet, long ptsUs);
        void measured(int fps, int kbps);
        void reconnect();
        void error(String message);
        void ready(int width, int height, boolean flashAvailable, boolean effects);
    }

    private final CameraManager manager;
    private final Listener listener;
    private final HandlerThread worker = new HandlerThread("Lensvia capture");
    private CaptureAvc avc;
    private Handler handler;
    private volatile boolean closed;

    private Settings settings;
    private CameraCharacteristics info;
    private CameraDevice device;
    private CameraCaptureSession session;
    private MediaCodec encoder;
    private StreamRate rate;
    private boolean dynamicRate;
    private int appliedBitrate;
    private Surface input;
    private volatile Renderer renderer;
    private volatile Reaction replacement;
    private final Context app;
    private final SharedPreferences prefs;
    private Preview preview;

    static final class Preview {
        final SurfaceTexture texture;
        final Surface surface;
        final int width, height;

        Preview(SurfaceTexture texture, int width, int height) {
            this.texture = texture;
            this.width = width;
            this.height = height;
            surface = new Surface(texture);
        }
    }
    private Size size;
    private boolean opening, configuring, flash, ready, warmedUp, focusLocked;
    private LowLight automatic;

    Capture(Context context, Settings settings, SharedPreferences prefs, Listener listener) {
        app = context.getApplicationContext();
        manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        this.settings = settings;
        this.prefs = prefs;
        this.listener = listener;
    }

    synchronized void start(Reaction replacement) {
        if (closed || handler != null) return;
        this.replacement = replacement;
        worker.start();
        handler = new Handler(worker.getLooper());
        handler.post(this::open);
    }

    @SuppressLint("MissingPermission")
    private void open() {
        if (closed) return;
        try {
            info = manager.getCameraCharacteristics(settings.camera);
            flash = Boolean.TRUE.equals(info.get(FLASH_INFO_AVAILABLE))
                    && Integer.valueOf(LENS_FACING_BACK).equals(info.get(LENS_FACING));
            prepareEncoder();
            if (closed) return;
            Size[] textures = info.get(SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(SurfaceTexture.class);
            if (textures != null && Arrays.asList(textures).contains(size)) {
                try {
                    renderer = new Renderer(size, input, new Look(prefs), replacement, (e, submitted) -> handler.post(() -> {
                        if (closed || renderer == null) return;
                        if (submitted) fail(e);
                        else retryDirect();
                    }));
                    renderer.motion(app, new Motion(prefs), settings);
                    renderer.preview(preview);
                } catch (IOException unavailable) {
                    // A partially initialized EGL window may still own the old surface.
                    releaseEncoder();
                    prepareEncoder();
                }
            }
            if (renderer == null && replacement != null) throw new IOException("Cannot restore replacement");
            if (closed) return;
            manager.openCamera(settings.camera, devices, handler);
            opening = true;
        } catch (Exception e) {
            fail(e);
        }
    }

    private void prepareEncoder() throws IOException {
        Size[] sizes = info.get(SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(MediaCodec.class);
        if (sizes == null) throw new IOException("No video sizes");
        Arrays.sort(sizes, (a, b) -> Integer.compare(distance(a), distance(b)));
        for (Size candidate : sizes) {
            if (closed) return;
            int width = candidate.getWidth(), height = candidate.getHeight();
            if (width > 1920 || height > 1080 || (width | height) % 2 != 0) continue;
            MediaFormat format = MediaFormat.createVideoFormat("video/avc", width, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, settings.bitrate);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, settings.fps);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            if (Build.VERSION.SDK_INT >= 29) {
                format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, settings.fps);
            }
            encoder = MediaCodec.createEncoderByType("video/avc");
            try {
                // Parameter sets and partial frames belong to this encoder only.
                avc = new CaptureAvc();
                encoder.setCallback(output);
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                input = encoder.createInputSurface();
                encoder.start();
                appliedBitrate = settings.bitrate;
                rate = new StreamRate(appliedBitrate);
                dynamicRate = true;
                size = candidate;
                return;
            } catch (IllegalArgumentException | IllegalStateException unsupportedSize) {
                releaseEncoder();
            }
        }
        throw new IOException("No compatible H.264 size");
    }

    private int distance(Size s) {
        return Math.abs(s.getWidth() - settings.width) + Math.abs(s.getHeight() - settings.height);
    }

    private final CameraDevice.StateCallback devices = new CameraDevice.StateCallback() {
        @Override public void onOpened(CameraDevice camera) {
            opening = false;
            device = camera;
            if (closed) release();
            else configure();
        }

        @Override public void onDisconnected(CameraDevice camera) {
            opening = false;
            device = camera;
            fail(new IOException("Camera disconnected"));
        }

        @Override public void onError(CameraDevice camera, int code) {
            opening = false;
            device = camera;
            fail(new IOException("Camera disconnected (" + code + ")"));
        }
    };

    synchronized void update(Settings value) {
        if (handler == null) settings = value;
        else if (!closed) handler.post(() -> {
            if (closed) return;
            boolean bitrateChanged = settings.bitrate != value.bitrate;
            if (renderer != null) {
                if (settings.rotation != value.rotation || settings.mirror != value.mirror)
                    renderer.motion(app, new Motion(prefs), value);
                else if (settings.zoom != value.zoom || settings.stabilization != value.stabilization)
                    renderer.resetBackground();
            }
            settings = value;
            if (bitrateChanged && encoder != null) {
                rate = new StreamRate(value.bitrate);
                if (!setBitrate(value.bitrate)) {
                    listener.reconnect();
                    return;
                }
            }
            apply();
        });
    }

    private boolean setBitrate(int value) {
        if (!dynamicRate) return false;
        Bundle params = new Bundle();
        params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, value);
        try {
            encoder.setParameters(params);
            appliedBitrate = value;
            return true;
        } catch (RuntimeException unsupported) {
            // An encoder rejecting its first change may only support a fixed rate.
            // If already reduced, keep retrying recovery once per measurement window.
            dynamicRate = appliedBitrate != settings.bitrate;
            return false;
        }
    }

    Renderer renderer() { return renderer; }
    Reaction replacement() {
        Renderer current = renderer;
        return current != null ? current.replacement() : replacement;
    }

    synchronized void updateMotion() {
        if (handler != null && !closed) handler.post(() -> {
            if (renderer != null) renderer.motion(app, new Motion(prefs), settings);
        });
    }

    synchronized void updateLook() {
        if (handler != null && !closed) handler.post(() -> {
            if (renderer != null) renderer.look(new Look(prefs));
        });
    }

    // The UI owns this surface. Removing it must leave the encoder running.
    synchronized void preview(Preview value) {
        if (handler == null) preview = value;
        else if (!closed) handler.post(() -> {
            if (value == preview) return;
            preview = value;
            if (renderer != null) renderer.preview(value);
            else configure();
        });
    }

    @SuppressWarnings("deprecation")
    private void configure() {
        if (closed || configuring || device == null) return;
        if (preview != null && !preview.surface.isValid()) preview = null;
        Preview target = renderer == null ? preview : null;
        configuring = true;
        session = null;
        try {
            if (target != null) target.texture.setDefaultBufferSize(size.getWidth(), size.getHeight());
            device.createCaptureSession(target == null ? Collections.singletonList(cameraTarget())
                    : Arrays.asList(input, target.surface), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession next) {
                    if (closed) return;
                    configuring = false;
                    session = next;
                    if (renderer == null && preview != target) configure();
                    else apply();
                }

                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    retryWithoutPreview(target, new IOException("Unsupported camera output"));
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException e) {
            retryWithoutPreview(target, e);
        }
    }

    private Surface cameraTarget() { return renderer == null ? input : renderer.input(); }

    // Before sending the first frame we can still switch to the original path
    // without changing the format of an active stream.
    private void retryDirect() {
        if (replacement != null) {
            fail(new IOException("Cannot bypass replacement"));
            return;
        }
        if (session != null) session.close();
        session = null;
        ready = false;
        releaseEncoder();
        try {
            prepareEncoder();
            configure();
        } catch (IOException | RuntimeException unavailable) {
            fail(unavailable);
        }
    }

    private void retryWithoutPreview(Preview target, Exception e) {
        configuring = false;
        if (renderer != null && !ready && !closed) retryDirect();
        else if (target == null || renderer != null) fail(e);
        else {
            if (preview == target) preview = null;
            configure();
        }
    }

    // Exposure time times ISO rises in the dark. Use sustained changes and
    // learn the torch's own contribution before looking for brighter light.
    static final class LowLight {
        boolean lit;
        private long since, settleUntil, brightLimit;

        boolean observe(long now, long exposure) {
            if (now < settleUntil) return false;
            if (lit) brightLimit = Math.min(1_500_000_000L, Math.max(brightLimit, exposure / 2));
            boolean change = lit ? exposure <= brightLimit : exposure >= 12_000_000_000L;
            if (!change) since = 0;
            else if (since == 0) since = now;
            else if (now - since >= (lit ? 4000 : 1200)) {
                lit = !lit;
                since = brightLimit = 0;
                settleUntil = now + 1200;
                return true;
            }
            return false;
        }
    }

    private final CameraCaptureSession.CaptureCallback meter = new CameraCaptureSession.CaptureCallback() {
        @Override public void onCaptureCompleted(CameraCaptureSession source, CaptureRequest request,
                                                 TotalCaptureResult result) {
            if (closed || source != session || automatic == null || !warmedUp) return;
            Long ns = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
            if (ns != null && ns > 0 && iso != null && iso > 0
                    && automatic.observe(SystemClock.elapsedRealtime(), ns * iso)) apply();
        }
    };

    private void apply() {
        if (closed || session == null) return;
        try {
            CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            request.addTarget(cameraTarget());
            if (renderer == null && preview != null) request.addTarget(preview.surface);
            request.set(CONTROL_AE_MODE, CONTROL_AE_MODE_ON);
            if (flash) {
                if (!settings.torch || !settings.autoTorch) automatic = null;
                else if (automatic == null) automatic = new LowLight();
                boolean light = settings.torch && (automatic == null || automatic.lit);
                request.set(FLASH_MODE, light ? FLASH_MODE_TORCH : FLASH_MODE_OFF);
            }
            Range<Integer> ev = info.get(CONTROL_AE_COMPENSATION_RANGE);
            if (ev != null) request.set(CONTROL_AE_EXPOSURE_COMPENSATION, ev.clamp(settings.ev));
            Range<Integer>[] ranges = info.get(CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            if (ranges != null && ranges.length > 0) {
                Range<Integer> best = Collections.min(Arrays.asList(ranges),
                        (a, b) -> Integer.compare(fpsDistance(a), fpsDistance(b)));
                request.set(CONTROL_AE_TARGET_FPS_RANGE, best);
            }
            if (supports(CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES, CONTROL_VIDEO_STABILIZATION_MODE_ON)) {
                request.set(CONTROL_VIDEO_STABILIZATION_MODE, settings.stabilization
                        ? CONTROL_VIDEO_STABILIZATION_MODE_ON : CONTROL_VIDEO_STABILIZATION_MODE_OFF);
            }
            Rect sensor = info.get(SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Float max = info.get(SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            if (sensor != null && max != null && settings.zoom > 1) {
                float zoom = Math.min(max, settings.zoom);
                Rect crop = new Rect(sensor);
                crop.inset((int) ((sensor.width() - sensor.width() / zoom) / 2),
                        (int) ((sensor.height() - sensor.height() / zoom) / 2));
                request.set(SCALER_CROP_REGION, crop);
            }
            if (info.getAvailableCaptureRequestKeys().contains(CONTROL_AWB_LOCK)) {
                request.set(CONTROL_AWB_LOCK, warmedUp && settings.lockWhiteBalance);
            }
            int mode = supports(CONTROL_AF_AVAILABLE_MODES, CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    ? CONTROL_AF_MODE_CONTINUOUS_VIDEO : CONTROL_AF_MODE_CONTINUOUS_PICTURE;
            boolean autofocus = supports(CONTROL_AF_AVAILABLE_MODES, mode);
            if (autofocus) request.set(CONTROL_AF_MODE, mode);
            session.setRepeatingRequest(request.build(), automatic == null ? null : meter, handler);
            if (autofocus && warmedUp && settings.lockFocus != focusLocked) {
                request.set(CONTROL_AF_TRIGGER, settings.lockFocus ? CONTROL_AF_TRIGGER_START
                        : CONTROL_AF_TRIGGER_CANCEL);
                session.capture(request.build(), null, handler);
                focusLocked = settings.lockFocus;
            }
            if (!ready) {
                ready = true;
                listener.ready(size.getWidth(), size.getHeight(), flash, renderer != null);
                // Allow AF/AWB to converge before applying persisted locks.
                MediaCodec active = encoder;
                handler.postDelayed(() -> {
                    if (closed || encoder != active) return;
                    warmedUp = true;
                    if (settings.lockFocus || settings.lockWhiteBalance) apply();
                }, 1000);
            }
        } catch (CameraAccessException | RuntimeException e) {
            retryWithoutPreview(preview, e);
        }
    }

    private int fpsDistance(Range<Integer> r) {
        return 100 * Math.abs(r.getUpper() - settings.fps) + Math.abs(r.getLower() - settings.fps);
    }

    private boolean supports(CameraCharacteristics.Key<int[]> key, int value) {
        int[] values = info.get(key);
        if (values != null) for (int v : values) if (v == value) return true;
        return false;
    }

    private final MediaCodec.Callback output = new MediaCodec.Callback() {
        @Override public void onInputBufferAvailable(MediaCodec codec, int index) {}

        @Override public void onOutputFormatChanged(MediaCodec codec, MediaFormat format) {
            if (codec == encoder && !closed) {
                avc.format(format.getByteBuffer("csd-0"), format.getByteBuffer("csd-1"));
            }
        }

        @Override public void onError(MediaCodec codec, MediaCodec.CodecException e) {
            if (codec == encoder) fail(e);
        }

        @Override public void onOutputBufferAvailable(MediaCodec codec, int index, MediaCodec.BufferInfo b) {
            if (closed || codec != encoder) return;
            try {
                CaptureAvc.Packet frame = null;
                if (b.size > 0) {
                    frame = avc.read(codec.getOutputBuffer(index),
                            (b.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0,
                            (b.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0,
                            Build.VERSION.SDK_INT >= 26 && (b.flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0);
                }
                codec.releaseOutputBuffer(index, false);
                if (frame != null && !closed) {
                    long before = SystemClock.elapsedRealtime();
                    if (!listener.frame(frame, b.presentationTimeUs)) {
                        listener.reconnect();
                        return;
                    }
                    if (!closed && rate.sent(frame.size(), before, SystemClock.elapsedRealtime())) {
                        listener.measured(rate.fps(), rate.kbps());
                        if (rate.target() != appliedBitrate) setBitrate(rate.target());
                    }
                }
                if ((b.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    throw new IOException("Encoder stopped");
                }
            } catch (IOException | RuntimeException e) {
                fail(e);
            }
        }
    };

    private void fail(Exception e) {
        boolean notify = !closed;
        closed = true;
        release();
        if (notify) listener.error(e.toString());
    }

    private void releaseEncoder() {
        if (renderer != null) replacement = renderer.replacement();
        if (encoder != null) encoder.release();
        if (renderer != null) {
            renderer.close();
        }
        renderer = null;
        if (input != null) input.release();
        encoder = null;
        input = null;
    }

    private void release() {
        if (device != null) device.close();
        device = null;
        session = null;
        releaseEncoder();
        // A pending open must always be allowed to deliver its device for closing.
        if (!opening) worker.quitSafely();
    }

    @Override public void close() {
        synchronized (this) {
            replacement = replacement();
            closed = true;
            if (handler == null) return;
        }
        if (Thread.currentThread() == worker) release();
        else {
            handler.postAtFrontOfQueue(this::release);
            try {
                worker.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
