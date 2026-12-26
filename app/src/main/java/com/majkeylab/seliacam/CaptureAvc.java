package com.majkeylab.seliacam;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Reassemble codec buffers into self-contained Annex B access units for Media Foundation. */
final class CaptureAvc {
    private static final int MAX_FRAME = 4 * 1024 * 1024; // Windows decoder limit
    private static final int HEADER = 13;
    private byte[] headers = new byte[0];
    private final Packet packet = new Packet();
    private int buffered;
    private boolean keyFrame;
    private enum Framing { ANNEX_B, LENGTH }
    private Framing framing;

    /** Borrowed until the next read. The capture callback sends it synchronously. */
    static final class Packet {
        private ByteBuffer bytes = ByteBuffer.allocate(HEADER + 65536);

        private ByteBuffer reserve(int size) {
            int end = HEADER + size;
            if (end > bytes.capacity()) {
                int capacity = Math.min(HEADER + MAX_FRAME, Math.max(end, bytes.capacity() * 2));
                bytes = ByteBuffer.wrap(Arrays.copyOf(bytes.array(), capacity));
            }
            bytes.limit(end);
            return bytes;
        }

        int size() { return bytes.limit() - HEADER; }

        /** A failed write or flush is a lost peer, separate from a codec failure. */
        boolean send(OutputStream out, long pts, int flags) {
            bytes.putInt(0, size());
            bytes.putLong(4, pts);
            bytes.put(12, (byte) flags);
            try {
                out.write(bytes.array(), 0, bytes.limit());
                out.flush();
                return true;
            } catch (IOException disconnected) {
                return false;
            }
        }
    }

    private static boolean completeLengths(ByteBuffer frame, int position) {
        while (position < frame.limit()) {
            if (frame.limit() - position < 5) return false;
            int size = frame.getInt(position);
            if (size <= 0 || size > frame.limit() - position - 4) return false;
            position += size + 4;
        }
        return true;
    }

    void format(ByteBuffer sps, ByteBuffer pps) {
        int first = sps == null ? 0 : sps.remaining();
        int second = pps == null ? 0 : pps.remaining();
        headers = new byte[first + second];
        if (sps != null) sps.duplicate().get(headers, 0, first);
        if (pps != null) pps.duplicate().get(headers, first, second);
    }

    Packet read(ByteBuffer data, boolean config, boolean key, boolean more) throws IOException {
        if (config) {
            if (headers.length == 0) format(data, null);
            return null;
        }
        keyFrame |= key;
        int offset = keyFrame ? headers.length : 0;
        if (data.remaining() > MAX_FRAME - buffered - offset) {
            throw new IOException("H.264 frame too large");
        }
        int length = buffered + data.remaining();
        ByteBuffer view = packet.reserve(offset + length);
        byte[] frame = view.array();
        if (more) {
            data.get(frame, HEADER + buffered, data.remaining());
            buffered = length;
            return null;
        }
        // The key flag may arrive on the final fragment. Only a split key frame
        // needs to move bytes to make room for the parameter sets.
        if (offset > 0) {
            if (buffered > 0) System.arraycopy(frame, HEADER, frame, HEADER + offset, buffered);
            System.arraycopy(headers, 0, frame, HEADER, offset);
        }
        offset += HEADER;
        data.get(frame, offset + buffered, data.remaining());
        buffered = 0;
        keyFrame = false;
        if (length < 4) throw new IOException("Incomplete H.264 frame");
        // A 256..511 byte NAL length has the same first three bytes as a short start code.
        // Decide once per encoder, after checking the entire candidate packet.
        if (framing == null) {
            framing = view.getInt(offset) != 1 && completeLengths(view, offset)
                    ? Framing.LENGTH : Framing.ANNEX_B;
        }
        if (framing == Framing.ANNEX_B) {
            if ((view.getInt(offset) >>> 8) == 1 || view.getInt(offset) == 1) return packet;
            throw new IOException("Missing H.264 start code");
        }
        while (offset < view.limit()) {
            if (view.limit() - offset < 4) throw new IOException("Incomplete H.264 length");
            int size = view.getInt(offset);
            if (size <= 0 || size > view.limit() - offset - 4) throw new IOException("Invalid H.264 length");
            view.putInt(offset, 1);
            offset += size + 4;
        }
        return packet;
    }
}
