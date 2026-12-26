package com.majkeylab.seliacam;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Standalone JDK test. No Android device, SDK, or media files required. */
public final class CaptureAvcTest {
    private static ByteBuffer data(int... bytes) {
        // A codec can return a window into a larger direct buffer.
        ByteBuffer b = ByteBuffer.allocateDirect(bytes.length + 2);
        b.put((byte) 42);
        for (int value : bytes) b.put((byte) value);
        b.put((byte) 43);
        b.position(1);
        b.limit(bytes.length + 1);
        return b;
    }

    private static byte[] payload(CaptureAvc.Packet packet) throws IOException {
        if (packet == null) return null;
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        long pts = 0x0102030405060708L;
        if (!packet.send(wire, pts, 5)) throw new AssertionError("Lost video packet");
        ByteBuffer b = ByteBuffer.wrap(wire.toByteArray());
        if (b.getInt() != packet.size() || b.getLong() != pts || b.get() != 5 || b.remaining() != packet.size())
            throw new AssertionError("Wrong video header or stale packet tail");
        return Arrays.copyOfRange(b.array(), 13, b.limit());
    }

    private static void expect(CaptureAvc.Packet packet, int... bytes) throws IOException {
        byte[] actual = payload(packet);
        boolean matches = bytes.length == 0 ? actual == null
                : actual != null && data(bytes).equals(ByteBuffer.wrap(actual));
        if (!matches) {
            throw new AssertionError("Unexpected frame " + Arrays.toString(actual));
        }
    }

    private static void reject(CaptureAvc avc, ByteBuffer invalid) {
        try {
            avc.read(invalid, false, true, false);
            throw new AssertionError("Accepted invalid input");
        } catch (IOException expected) {
            // Invalid or excessive units must be rejected before transmission.
        }
    }

    public static void main(String[] args) throws IOException {
        CaptureAvc avc = new CaptureAvc();
        ByteBuffer sps = data(0, 0, 0, 1, 103, 7);
        avc.format(sps, data(0, 0, 0, 1, 104, 8));
        if (sps.position() != 1) throw new AssertionError("Consumed caller's format buffer");
        expect(avc.read(data(0, 0, 0, 1, 101, 2), false, true, false),
                0, 0, 0, 1, 103, 7, 0, 0, 0, 1, 104, 8, 0, 0, 0, 1, 101, 2);
        expect(avc.read(data(0, 0, 1, 65, 123), false, false, false), 0, 0, 1, 65, 123);

        // Convert every length-prefixed unit, including a split key frame.
        avc = new CaptureAvc();
        avc.format(sps, data(0, 0, 0, 1, 104, 8));
        ByteBuffer ambiguous = ByteBuffer.allocate(304);
        ambiguous.putInt(0, 300).put(4, (byte)65);
        byte[] converted = payload(avc.read(ambiguous, false, false, false));
        if (ByteBuffer.wrap(converted).getInt() != 1 || converted[4] != 65)
            throw new AssertionError("Misread a 300-byte unit as a three-byte start code");
        expect(avc.read(data(0, 0, 0, 2, 65, 3, 0, 0, 0, 2, 65, 8), false, false, false),
                0, 0, 0, 1, 65, 3, 0, 0, 0, 1, 65, 8);
        expect(avc.read(data(0, 0, 0, 2), false, true, true));
        expect(avc.read(data(101, 2), false, false, false),
                0, 0, 0, 1, 103, 7, 0, 0, 0, 1, 104, 8, 0, 0, 0, 1, 101, 2);
        // A shorter, malformed packet must not borrow bytes from the previous one.
        reject(avc, data(0, 0, 0, 6, 65, 1));

        avc = new CaptureAvc();
        avc.format(sps, null);
        expect(avc.read(data(0, 0, 0, 1, 101), false, false, true));
        ByteBuffer tail = ByteBuffer.allocateDirect(100_000);
        tail.put(99_999, (byte) 77);
        CaptureAvc.Packet big = avc.read(tail, false, true, false);
        byte[] bytes = payload(big);
        if (bytes.length != 100_011 || bytes[4] != 103 || bytes[10] != 101 || bytes[100_010] != 77)
            throw new AssertionError("Lost split key frame during growth");
        CaptureAvc.Packet shortFrame = avc.read(data(0, 0, 1, 65, 3), false, false, false);
        if (shortFrame != big) throw new AssertionError("Packet was not reused");
        expect(shortFrame, 0, 0, 1, 65, 3);
        OutputStream disconnected = new OutputStream() {
            @Override public void write(int b) throws IOException { throw new IOException("Peer closed"); }
        };
        if (shortFrame.send(disconnected, 0, 0) ||
                shortFrame.send(new BufferedOutputStream(disconnected, 2048), 0, 0))
            throw new AssertionError("Disconnected peer counted as a completed frame");

        avc = new CaptureAvc();
        expect(avc.read(data(0, 0, 0, 1, 103, 7, 0, 0, 0, 1, 104, 8), true, false, false));
        expect(avc.read(data(0, 0, 0, 1, 101, 2), false, true, false),
                0, 0, 0, 1, 103, 7, 0, 0, 0, 1, 104, 8, 0, 0, 0, 1, 101, 2);
        reject(new CaptureAvc(), data(0, 0));
        reject(new CaptureAvc(), data(0, 0, 0, 10, 101));
        reject(new CaptureAvc(), data(0, 0, 0, 0));
        // Headers and buffered fragments count toward the receiver's 4 MiB limit.
        expect(avc.read(data(0, 0, 0, 1), false, true, true));
        reject(avc, ByteBuffer.allocate(4 * 1024 * 1024 - 12));
        System.out.println("CaptureAvc tests passed");
    }
}
