package com.majkeylab.seliacam;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Reassemble codec buffers into self-contained Annex B access units for Media Foundation. */
final class CaptureAvc {
    private static final int MAX_FRAME = 4 * 1024 * 1024; // Windows decoder limit
    private byte[] headers = new byte[0];
    private ByteArrayOutputStream partial;
    private boolean keyFrame;

    void format(ByteBuffer sps, ByteBuffer pps) {
        int first = sps == null ? 0 : sps.remaining();
        int second = pps == null ? 0 : pps.remaining();
        headers = new byte[first + second];
        if (sps != null) sps.duplicate().get(headers, 0, first);
        if (pps != null) pps.duplicate().get(headers, first, second);
    }

    byte[] read(ByteBuffer data, boolean config, boolean key, boolean more) throws IOException {
        if (config) {
            if (headers.length == 0) format(data, null);
            return null;
        }
        keyFrame |= key;
        int buffered = partial == null ? 0 : partial.size();
        int offset = keyFrame ? headers.length : 0;
        if (data.remaining() > MAX_FRAME - buffered - offset) {
            throw new IOException("H.264 frame too large");
        }
        if (more || partial != null) {
            if (partial == null) partial = new ByteArrayOutputStream();
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            partial.write(chunk);
            if (more) return null;
            data = ByteBuffer.wrap(partial.toByteArray());
            partial = null;
        }
        keyFrame = false;
        byte[] frame = new byte[offset + data.remaining()];
        System.arraycopy(headers, 0, frame, 0, offset);
        data.get(frame, offset, frame.length - offset);
        // Most encoders already include start codes. Some emit four-byte NAL lengths.
        if (frame.length - offset >= 4 && frame[offset] == 0 && frame[offset + 1] == 0
                && (frame[offset + 2] == 1 || (frame[offset + 2] == 0 && frame[offset + 3] == 1))) {
            return frame;
        }
        ByteBuffer view = ByteBuffer.wrap(frame);
        while (offset < frame.length) {
            if (frame.length - offset < 4) throw new IOException("Incomplete H.264 length");
            int size = view.getInt(offset);
            if (size <= 0 || size > frame.length - offset - 4) throw new IOException("Invalid H.264 length");
            view.putInt(offset, 1);
            offset += size + 4;
        }
        return frame;
    }
}
