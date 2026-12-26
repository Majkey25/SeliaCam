package com.majkeylab.seliacam;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import android.security.KeyPairGeneratorSpec;
import android.util.Base64;
import java.io.IOException;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Calendar;
import java.util.Collections;
import java.util.Locale;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.security.auth.x500.X500Principal;

/** Provision a pinned TLS connection over authorized ADB or an explicit one-time pairing. */
final class Pairing {
    static final String ALIAS = "SeliaCam.WiFi";
    final String token;
    final String pin;
    private final SSLContext tls;
    private byte[] code;
    private long expires;
    private int attempts;

    @SuppressWarnings("deprecation") // KeyPairGeneratorSpec supports Android 5 too.
    Pairing(Context context) throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (!keys.containsAlias(ALIAS)) {
            Calendar start = Calendar.getInstance();
            Calendar end = Calendar.getInstance();
            end.add(Calendar.YEAR, 20);
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
            generator.initialize(new KeyPairGeneratorSpec.Builder(context).setAlias(ALIAS)
                    .setKeySize(2048).setSubject(new X500Principal("CN=SeliaCam"))
                    .setSerialNumber(BigInteger.ONE).setStartDate(start.getTime())
                    .setEndDate(end.getTime()).build());
            generator.generateKeyPair();
        }
        pin = Base64.encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(keys.getCertificate(ALIAS).getEncoded()), Base64.NO_WRAP);
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, null);
        tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);
        SharedPreferences store = context.getSharedPreferences("pairing", 0);
        if (!store.contains("token")) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            if (!store.edit().putString("token", Base64.encodeToString(random, Base64.NO_WRAP)).commit())
                throw new IllegalStateException("Could not save pairing");
        }
        token = store.getString("token", null);
        if (token == null) throw new IllegalStateException("Pairing storage unavailable");
    }

    SSLSocket wrap(Socket transport) throws IOException {
        SSLSocket socket = (SSLSocket) tls.getSocketFactory().createSocket(transport,
                transport.getInetAddress().getHostAddress(), transport.getPort(), true);
        socket.setUseClientMode(false);
        socket.setEnabledProtocols(new String[]{"TLSv1.2"});
        return socket;
    }

    synchronized String manualCode(InetAddress address) {
        String digits = String.format(Locale.ROOT, "%08d", new SecureRandom().nextInt(100_000_000));
        code = digits.getBytes(StandardCharsets.US_ASCII);
        expires = SystemClock.elapsedRealtime() + 120_000L;
        attempts = 5;
        byte[] digest = Base64.decode(pin, Base64.NO_WRAP);
        StringBuilder fingerprint = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i > 0 && i % 2 == 0) fingerprint.append(' ');
            fingerprint.append(String.format(Locale.ROOT, "%02X", digest[i]));
        }
        return "IP  " + address.getHostAddress() + "\nSHA-256  " + fingerprint + "\nPIN  " + digits;
    }

    synchronized boolean redeem(byte[] guess) {
        if (code == null || attempts == 0 || SystemClock.elapsedRealtime() >= expires) return false;
        attempts--;
        if (!MessageDigest.isEqual(code, guess)) return false;
        code = null;
        return true;
    }

    // Downstream tethering interfaces do not appear in ConnectivityManager's upstream networks.
    static InetAddress tetherAddress() throws SocketException {
        for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!nic.getName().matches("(rndis|usb|ncm)[0-9]+") || !nic.isUp()) continue;
            for (InetAddress ip : Collections.list(nic.getInetAddresses())) {
                if (ip instanceof Inet4Address && ip.isSiteLocalAddress()) return ip;
            }
        }
        return null;
    }

    static InetAddress address(Context context) {
        ConnectivityManager manager = (ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue;
            LinkProperties props = manager.getLinkProperties(network);
            if (props == null) continue;
            for (LinkAddress link : props.getLinkAddresses()) {
                InetAddress ip = link.getAddress();
                if (ip instanceof Inet4Address && ip.isSiteLocalAddress()) return ip;
            }
        }
        return null;
    }
}
