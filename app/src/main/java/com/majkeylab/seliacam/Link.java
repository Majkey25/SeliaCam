package com.majkeylab.seliacam;

import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;

/** ADB connects directly to an abstract socket. Network mode binds only the selected interface. */
final class Link implements Closeable {
    interface Handler {
        void waiting(String address);
        void serve(Closeable peer, InputStream input, DataOutputStream output) throws Exception;
        void failed(boolean wifi);
    }

    private static final int CLIENT_LIMIT = 3;
    private static final int LOGIN_MS = 4000;
    private final Context context;
    private final boolean network, tether;
    private final Handler handler;
    private volatile boolean closed;
    private volatile LocalServerSocket usb;
    private volatile Closeable cable;
    private volatile ServerSocket wifi;
    private final Set<Socket> clients = new HashSet<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(CLIENT_LIMIT,
            task -> new Thread(task, "SeliaCam-client"));
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1,
            task -> new Thread(task, "SeliaCam-deadline"));
    private Socket streaming;
    private Pairing pairing;
    private InetAddress address;

    Link(Context context, boolean wireless, boolean tether, Handler handler) {
        this.context = context;
        this.network = wireless || tether;
        this.tether = tether;
        this.handler = handler;
        deadlines.setRemoveOnCancelPolicy(true);
    }

    String manualCode() {
        return closed || wifi == null ? null : pairing.manualCode(address);
    }

    private void sendPair(DataOutputStream output) throws IOException {
        output.writeBytes("PAIR " + address.getHostAddress() + " "
                + pairing.pin + " " + pairing.token + "\n");
    }

    // A name query never enters Handler.serve or requests camera/microphone access.
    private void sendName(DataOutputStream output) throws IOException {
        NameSocket.send(context.getSharedPreferences("settings", 0), output);
    }

    void start() {
        new Thread(() -> {
            try {
                if (network) {
                    startWifi(tether ? Pairing.tetherAddress() : Pairing.address(context), 47562);
                }
                if (closed) return;
                usb = new LocalServerSocket("com.majkeylab.seliacam.v1");
                if (closed) return;
                handler.waiting(network ? address.getHostAddress() : "");
                while (!closed) {
                    LocalSocket client = usb.accept();
                    cable = client;
                    try (LocalSocket ignored = client) {
                        if (closed || client.getPeerCredentials().getUid() != 2000) continue;
                        client.setSoTimeout(2500);
                        InputStream input = client.getInputStream();
                        int command = input.read();
                        if (command == 'N') {
                            sendName(new DataOutputStream(client.getOutputStream()));
                            continue;
                        }
                        if (command != 'S' && command != 'P' && command != 'W') continue;
                        DataOutputStream output = new DataOutputStream(client.getOutputStream());
                        if (network) {
                            if (command != 'W') sendPair(output);
                        } else {
                            output.writeBytes("USB\n");
                            if (command != 'P') handler.serve(client, input, output);
                        }
                    } catch (Exception disconnected) {
                        // Closing a camera graph or unplugging the cable ends one session.
                    } finally {
                        cable = null;
                    }
                }
            } catch (Exception e) {
                if (!closed) handler.failed(network);
            } finally {
                close();
            }
        }, "SeliaCam-USB").start();
    }

    int startWifi(InetAddress ip, int port) throws Exception {
        if (!network || ip == null) throw new IOException("Network unavailable");
        Pairing credentials = new Pairing(context);
        synchronized (this) {
            if (closed || wifi != null) throw new IOException("Link unavailable");
            address = ip;
            pairing = credentials;
            wifi = new ServerSocket(port, CLIENT_LIMIT, ip);
            new Thread(this::listenWifi, "SeliaCam-WiFi").start();
            return wifi.getLocalPort();
        }
    }

    private void listenWifi() {
        try {
            while (!closed) {
                Socket socket = wifi.accept();
                dispatch(socket, SystemClock.elapsedRealtime() + LOGIN_MS);
            }
        } catch (IOException e) {
            if (!closed) handler.failed(true);
        }
    }

    private synchronized void dispatch(Socket socket, long deadline) {
        // Reserve capacity before queueing either work item. Keep the slot until the worker exits.
        if (closed || clients.size() >= CLIENT_LIMIT) {
            release(socket);
            return;
        }
        clients.add(socket);
        ScheduledFuture<?> timeout = deadlines.schedule(() -> expire(socket),
                deadline - SystemClock.elapsedRealtime(), TimeUnit.MILLISECONDS);
        workers.execute(() -> serveWifi(socket, deadline, timeout));
    }

    private synchronized void expire(Socket socket) {
        // Close the underlying transport even if the TLS provider is waiting inside a handshake.
        if (socket != streaming) release(socket);
    }

    private void serveWifi(Socket socket, long deadline, ScheduledFuture<?> timeout) {
        try (Socket transport = socket; SSLSocket tls = pairing.wrap(transport)) {
            transport.setTcpNoDelay(true);
            tls.setSoTimeout(LOGIN_MS);
            tls.startHandshake();
            InputStream input = tls.getInputStream();
            DataOutputStream output = new DataOutputStream(tls.getOutputStream());
            if (!authenticate(input, output, deadline)) return;
            synchronized (this) {
                if (closed || streaming != null || socket.isClosed()
                        || SystemClock.elapsedRealtime() >= deadline) return;
                streaming = socket;
                timeout.cancel(false);
            }
            output.writeBytes(tether ? "TETHER\n" : "WIFI\n");
            handler.serve(socket, input, output);
        } catch (Exception disconnected) {
            // A failed handshake or disconnected peer only ends this session.
        } finally {
            timeout.cancel(false);
            synchronized (this) {
                if (streaming == socket) streaming = null;
                clients.remove(socket);
            }
        }
    }

    private boolean authenticate(InputStream input, DataOutputStream output, long deadline) throws IOException {
        int first = input.read();
        if (first < 0) return false;
        // Both prefixes are outside the Base64 alphabet of persisted credentials.
        boolean query = first == '?';
        boolean manual = first == '!';
        byte[] auth = new byte[manual ? 8 : 44];
        int used = 0;
        if (!manual && !query) auth[used++] = (byte)first;
        while (used < auth.length) {
            int n = input.read(auth, used, auth.length - used);
            if (n <= 0 || SystemClock.elapsedRealtime() >= deadline) return false;
            used += n;
        }
        if (closed) return false;
        if (!manual) {
            if (!MessageDigest.isEqual(auth, pairing.token.getBytes(StandardCharsets.US_ASCII))) return false;
            if (!query) return true;
            sendName(output);
            return false;
        }
        if (pairing.redeem(auth)) sendPair(output);
        return false;
    }

    static void release(Closeable peer) {
        if (peer != null) try { peer.close(); } catch (IOException ignored) { }
    }

    @Override public synchronized void close() {
        closed = true;
        release(wifi);
        for (Socket client : clients) release(client);
        clients.clear();
        deadlines.shutdownNow();
        // Closing the sockets ends I/O. Let the stream worker join the capture and audio threads.
        workers.shutdown();
        LocalServerSocket server = usb;
        if (server != null) {
            try { Os.shutdown(server.getFileDescriptor(), OsConstants.SHUT_RDWR); } catch (Exception ignored) { }
            try { server.close(); } catch (IOException ignored) { }
        }
        release(cable);
    }
}
