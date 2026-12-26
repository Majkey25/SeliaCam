package com.majkeylab.seliacam;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.SystemClock;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

/** Real Android TLS on a private loopback port. No service, USB listener or camera. */
final class LinkTest implements Link.Handler {
    private final Context context;
    private final InetAddress local = InetAddress.getLoopbackAddress();
    private final AtomicInteger streams = new AtomicInteger();
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch stopped = new CountDownLatch(1);
    private final SSLContext client;
    private int port;
    private volatile boolean failed;

    LinkTest(Context target) throws Exception {
        context = new ContextWrapper(target) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return super.getSharedPreferences("test_" + name, mode);
            }
        };
        client = SSLContext.getInstance("TLS");
    }

    private void trustTestKey() throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null);
        trust.setCertificateEntry("test", keys.getCertificate(Pairing.ALIAS));
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trust);
        client.init(null, factory.getTrustManagers(), null);
    }

    long run() throws Exception {
        SharedPreferences store = context.getSharedPreferences("pairing", 0);
        try (Link wifi = new Link(context, true, false, this)) {
            port = wifi.startWifi(local, 0);
            trustTestKey();
            String token;
            long elapsed;
            long start = SystemClock.elapsedRealtime();
            try (Socket delayed = new Socket(local, port)) {
                String code = wifi.manualCode();
                String reply = request("!" + code.substring(code.length() - 8));
                check(reply.startsWith("PAIR " + local.getHostAddress() + " "), "Pairing");
                token = reply.split(" ")[3];
                check(request("?" + token).startsWith("NAME "), "Metadata");
                check(streams.get() == 0, "Metadata started capture");
                // Start TLS late. Authentication must not receive a new four-second budget.
                SystemClock.sleep(Math.max(0, 1800 - (SystemClock.elapsedRealtime() - start)));
                try (SSLSocket pending = connect(delayed)) {
                    expectClosed(pending, 3900);
                    elapsed = SystemClock.elapsedRealtime() - start;
                    check(elapsed >= 3500 && elapsed < 5400, "Login deadline " + elapsed);
                }
            }
            try (SSLSocket video = connect(new Socket(local, port))) {
                begin(video, token, "WIFI");
                try (SSLSocket second = connect(new Socket(local, port))) {
                    send(second, token);
                    expectClosed(second, 1500);
                }
                check(streams.get() == 1, "Overlapping streams");
                try (Socket pending = new Socket(local, port)) {
                    // The active stream must survive its original login timer and the pending one.
                    SystemClock.sleep(2000);
                    video.getOutputStream().write(1);
                    expectClosed(pending, 3300);
                    video.getOutputStream().write(1);
                    check(video.getInputStream().read() == 1, "Active stream expired");
                }
                try (SSLSocket waiting = connect(new Socket(local, port));
                     SSLSocket other = connect(new Socket(local, port));
                     Socket excess = new Socket(local, port)) {
                    expectClosed(excess, 1500);
                    store.edit().clear().apply();
                    wifi.close();
                    release.countDown();
                    check(stopped.await(2, TimeUnit.SECONDS) && !failed, "Stream cleanup interrupted");
                    expectClosed(waiting, 1500);
                    expectClosed(other, 1500);
                    expectClosed(video, 1500);
                }
            }
            try (Link tether = new Link(context, false, true, this)) {
                port = tether.startWifi(local, port);
                try (SSLSocket old = connect(new Socket(local, port))) {
                    send(old, token);
                    expectClosed(old, 1500);
                }
                try (SSLSocket video = connect(new Socket(local, port));
                     Socket pending = new Socket(local, port)) {
                    begin(video, store.getString("token", null), "TETHER");
                    tether.close();
                    expectClosed(pending, 1500);
                    expectClosed(video, 1500);
                }
            }
            check(streams.get() == 2 && !failed, "Unexpected session count or listener failure");
            return elapsed;
        } finally {
            store.edit().clear().apply();
        }
    }

    private SSLSocket connect(Socket socket) throws IOException {
        try {
            SSLSocket tls = (SSLSocket)client.getSocketFactory().createSocket(socket, "localhost", port, true);
            tls.setSoTimeout(5500);
            tls.startHandshake();
            return tls;
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    private static void send(Socket socket, String message) throws IOException {
        socket.getOutputStream().write(message.getBytes(StandardCharsets.US_ASCII));
    }

    private String request(String command) throws IOException {
        try (SSLSocket socket = connect(new Socket(local, port))) {
            send(socket, command);
            return line(socket.getInputStream());
        }
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder text = new StringBuilder();
        int c;
        while ((c = in.read()) != '\n') {
            check(c >= 0 && text.length() < 256, "Invalid response");
            text.append((char)c);
        }
        return text.toString();
    }

    private static void begin(Socket video, String token, String mode) throws IOException {
        send(video, token);
        DataInputStream in = new DataInputStream(video.getInputStream());
        check(line(in).equals(mode), "Transport");
        check(in.readInt() == 6 && in.readLong() == 42 && in.readByte() == 0
                && in.readInt() == 1 && in.readUnsignedShort() == 0x6501, "Video packet");
    }

    private static void expectClosed(Socket socket, int ms) throws IOException {
        socket.setSoTimeout(ms);
        try {
            check(socket.getInputStream().read() == -1, "Unexpected data");
        } catch (SocketTimeoutException timeout) {
            throw timeout;
        } catch (IOException reset) {
            // Either EOF or a connection reset signals that the peer closed.
        }
    }

    @Override public void waiting(String ip) { }
    @Override public void failed(boolean wifi) { failed = true; }
    @Override public void serve(Closeable peer, InputStream in, DataOutputStream out) throws IOException {
        streams.incrementAndGet();
        ByteBuffer data = ByteBuffer.wrap(new byte[]{0, 0, 0, 1, 0x65, 1});
        check(new CaptureAvc().read(data, false, true, false).send(out, 42, 0), "Video write");
        if (in.read() == 1 && in.read() == 1) {
            out.write(1);
            // Simulate CameraService waiting for capture workers to release their devices.
            try {
                if (!release.await(5, TimeUnit.SECONDS)) failed = true;
            } catch (InterruptedException interrupted) {
                failed = true;
                Thread.currentThread().interrupt();
            } finally {
                stopped.countDown();
            }
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
