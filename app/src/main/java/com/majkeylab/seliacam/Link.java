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
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/** ADB connects directly to an abstract socket. Network mode binds only the selected interface. */
final class Link implements Closeable {
    interface Handler {
        void waiting(String address);
        void serve(Closeable peer, InputStream input, DataOutputStream output) throws Exception;
        void failed(boolean wifi);
    }

    private final Context context;
    private final boolean network, tether;
    private final Handler handler;
    private volatile boolean closed;
    private volatile LocalServerSocket usb;
    private volatile SSLServerSocket wifi;
    private volatile Closeable cable, radio;
    private Pairing pairing;
    private InetAddress address;

    Link(Context context, boolean wireless, boolean tether, Handler handler) {
        this.context = context;
        this.network = wireless || tether;
        this.tether = tether;
        this.handler = handler;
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
        String name = context.getSharedPreferences("settings", 0).getString(CameraLabel.KEY, CameraLabel.DEFAULT);
        if (!CameraLabel.valid(name)) name = CameraLabel.DEFAULT;
        output.writeBytes("NAME " + android.util.Base64.encodeToString(
                name.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP) + "\n");
        output.flush();
    }

    void start() {
        new Thread(() -> {
            try {
                if (network) {
                    address = tether ? Pairing.tetherAddress() : Pairing.address(context);
                    if (address == null) throw new IOException("Network unavailable");
                    pairing = new Pairing(context);
                    if (closed) return;
                    wifi = pairing.listen(address);
                    new Thread(this::listenWifi, "SeliaCam-WiFi").start();
                }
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

    private void listenWifi() {
        try {
            while (!closed) {
                SSLSocket socket = (SSLSocket)wifi.accept();
                radio = socket;
                try (Socket ignored = socket) {
                    if (closed) return;
                    socket.setTcpNoDelay(true);
                    socket.setSoTimeout(4000);
                    socket.startHandshake();
                    InputStream input = socket.getInputStream();
                    DataOutputStream output = new DataOutputStream(socket.getOutputStream());
                    if (!authenticate(input, output) || closed) continue;
                    output.writeBytes(tether ? "TETHER\n" : "WIFI\n");
                    handler.serve(socket, input, output);
                } catch (Exception disconnected) {
                    // A failed TLS handshake must not stop the listener.
                } finally {
                    radio = null;
                }
            }
        } catch (IOException e) {
            if (!closed) handler.failed(true);
        }
    }

    private boolean authenticate(InputStream input, DataOutputStream output) throws IOException {
        long deadline = SystemClock.elapsedRealtime() + 4000L;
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
        if (!manual) {
            if (!MessageDigest.isEqual(auth, pairing.token.getBytes(StandardCharsets.US_ASCII))) return false;
            if (!query) return true;
            sendName(output);
            return false;
        }
        if (!closed && pairing.redeem(auth)) sendPair(output);
        return false;
    }

    static void release(Closeable peer) {
        if (peer != null) try { peer.close(); } catch (IOException ignored) { }
    }

    @Override public void close() {
        closed = true;
        LocalServerSocket server = usb;
        if (server != null) {
            try { Os.shutdown(server.getFileDescriptor(), OsConstants.SHUT_RDWR); } catch (Exception ignored) { }
            try { server.close(); } catch (IOException ignored) { }
        }
        release(wifi);
        release(cable);
        release(radio);
    }
}
