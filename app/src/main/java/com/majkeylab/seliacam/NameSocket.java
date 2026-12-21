package com.majkeylab.seliacam;

import android.content.SharedPreferences;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.Os;
import android.system.OsConstants;
import android.util.Base64;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Shell-only metadata endpoint shared by the visible activity and the enabled service.
 * The video listener can be occupied by a call, or entirely absent when the camera is off. */
final class NameSocket {
    private static int owners;
    private static LocalServerSocket server;

    static synchronized void acquire(SharedPreferences prefs) {
        owners++;
        if (server != null) return;
        try {
            LocalServerSocket socket = new LocalServerSocket("com.majkeylab.seliacam.name.v1");
            server = socket;
            new Thread(() -> listen(socket, prefs), "SeliaCam-name").start();
        } catch (IOException unavailable) {
            // The original, authenticated name requests still work on the video endpoints.
        }
    }

    static synchronized void release() {
        if (--owners != 0 || server == null) return;
        try { Os.shutdown(server.getFileDescriptor(), OsConstants.SHUT_RDWR); }
        catch (Exception ignored) { }
        try { server.close(); } catch (IOException ignored) { }
        server = null;
    }

    static void send(SharedPreferences prefs, DataOutputStream out) throws IOException {
        String name = prefs.getString(CameraLabel.KEY, CameraLabel.DEFAULT);
        if (!CameraLabel.valid(name)) name = CameraLabel.DEFAULT;
        out.writeBytes("NAME " + Base64.encodeToString(name.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP) + "\n");
        out.flush();
    }

    private static void listen(LocalServerSocket socket, SharedPreferences prefs) {
        while (true) {
            LocalSocket client;
            try { client = socket.accept(); }
            catch (IOException closed) { return; }
            try (LocalSocket ignored = client) {
                if (client.getPeerCredentials().getUid() != 2000) continue;
                client.setSoTimeout(1000);
                if (client.getInputStream().read() == 'N')
                    send(prefs, new DataOutputStream(client.getOutputStream()));
            } catch (IOException disconnected) { /* Unplugged or timed out. */ }
        }
    }
}
