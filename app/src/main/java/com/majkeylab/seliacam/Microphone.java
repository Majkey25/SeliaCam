package com.majkeylab.seliacam;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Process;

import java.io.IOException;

/** One connection. The transport must consume the reusable PCM buffer before returning. */
final class Microphone implements AutoCloseable {
    interface Listener {
        void pcm(byte[] data, int length) throws IOException;
        void error();
    }

    private static final int RATE = 48000;
    private static final int SAMPLES = RATE / 50; // 20 ms per packet
    private final Listener listener;
    private final Thread worker = new Thread(this::record, "SeliaCam microphone");
    private volatile boolean closed;
    private AudioRecord active;

    Microphone(Listener listener) {
        this.listener = listener;
    }

    synchronized void start() {
        if (!closed && worker.getState() == Thread.State.NEW) worker.start();
    }

    @SuppressLint("MissingPermission")
    private void record() {
        AudioRecord source = null;
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            int channel = AudioFormat.CHANNEL_IN_MONO;
            int format = AudioFormat.ENCODING_PCM_16BIT;
            int minBytes = AudioRecord.getMinBufferSize(RATE, channel, format);
            if (minBytes <= 0) throw new IOException("Unsupported microphone format");
            source = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                    channel, format, Math.max(minBytes, 4 * SAMPLES * 2));
            synchronized (this) {
                if (closed) return;
                source.startRecording();
                if (source.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                    throw new IOException("Microphone unavailable");
                active = source;
            }
            short[] samples = new short[SAMPLES];
            byte[] pcm = new byte[SAMPLES * 2];
            while (!closed) {
                int count = source.read(samples, 0, samples.length);
                if (closed) break;
                if (count <= 0) throw new IOException("Audio capture failed");
                for (int i = 0; i < count; ++i) {
                    pcm[2 * i] = (byte) samples[i];
                    pcm[2 * i + 1] = (byte) (samples[i] >>> 8);
                }
                listener.pcm(pcm, count * 2);
            }
        } catch (IOException | RuntimeException failure) {
            if (!closed) listener.error();
        } finally {
            synchronized (this) {
                active = null;
                if (source != null) source.release();
            }
        }
    }

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            // Unblock a pending read. Only the recording thread releases the handle.
            if (active != null) {
                try { active.stop(); } catch (IllegalStateException ignored) { }
            }
        }
        if (Thread.currentThread() == worker) return;
        try { worker.join(500); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
