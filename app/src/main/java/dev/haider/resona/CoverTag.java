package dev.haider.resona;

import java.io.*;
import java.nio.charset.StandardCharsets;

/** Edits a staged copy only. Keeps unknown frames and copies the audio verbatim. */
public final class CoverTag {
    private static final int MAX_TAG = 16 * 1024 * 1024;

    private static int size(byte[] bytes, int offset, int bits) throws IOException {
        int result = 0;
        for (int i = 0; i < 4; i++) {
            int b = bytes[offset + i] & 255;
            if (b >= 1 << bits) throw new IOException("Invalid ID3 size");
            result = (result << bits) | b;
        }
        return result;
    }

    private static void writeSize(OutputStream out, int value, int bits) throws IOException {
        for (int i = 3; i >= 0; i--) out.write((value >>> (i * bits)) & ((1 << bits) - 1));
    }

    private static boolean isFront(byte[] tag, int start, int end) throws IOException {
        if (tag[start + 9] != 0) throw new IOException("Unsupported picture frame flags");
        int i = start + 11; // frame header + encoding byte
        while (i < end && tag[i] != 0) i++;
        if (i + 2 >= end) throw new IOException("Malformed cover frame");
        return tag[i + 1] == 3;
    }

    private static void copyFrames(byte[] tag, OutputStream out, int bits) throws IOException {
        int offset = 0;
        while (offset < tag.length && tag[offset] != 0) {
            if (tag.length - offset < 10) throw new IOException("Truncated ID3 frame");
            String name = new String(tag, offset, 4, StandardCharsets.US_ASCII);
            if (!name.matches("[A-Z0-9]{4}")) throw new IOException("Invalid ID3 frame");
            int length = size(tag, offset + 4, bits);
            if (length <= 0 || length > tag.length - offset - 10)
                throw new IOException("Invalid frame length");
            int end = offset + 10 + length;
            if (!name.equals("APIC") || !isFront(tag, offset, end))
                out.write(tag, offset, end - offset);
            offset = end;
        }
        for (; offset < tag.length; offset++)
            if (tag[offset] != 0) throw new IOException("Invalid ID3 padding");
    }

    public static void replace(File original, File staged, byte[] jpeg) throws IOException {
        if (original.getCanonicalFile().equals(staged.getCanonicalFile()))
            throw new IOException("Use a separate staging file");
        if (jpeg.length < 4 || jpeg.length > 4 * 1024 * 1024 || jpeg[0] != -1 ||
            jpeg[1] != -40 || jpeg[jpeg.length-2] != -1 || jpeg[jpeg.length-1] != -39)
            throw new IOException("Invalid or oversized JPEG");
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(original)))) {
            in.mark(10);
            byte[] header = new byte[10];
            in.readFully(header);
            int version = 3;
            byte[] tag = new byte[0];
            if (header[0] == 'I' && header[1] == 'D' && header[2] == '3') {
                version = header[3];
                if ((version != 3 && version != 4) || header[4] != 0 || header[5] != 0)
                    throw new IOException("Unsupported ID3 version or tag flags");
                int length = size(header, 6, 7);
                if (length > MAX_TAG) throw new IOException("ID3 tag too large");
                tag = new byte[length];
                in.readFully(tag);
            } else in.reset();

            in.mark(4);
            int sync = in.readUnsignedShort();
            int rate = in.readUnsignedByte();
            if ((sync & 0xffe6) != 0xffe2 || (sync & 0x18) == 8 ||
                (rate & 12) == 12 || (rate & 240) == 240)
                throw new IOException("Expected MPEG Layer III audio");
            in.reset();
            int bits = version == 4 ? 7 : 8;
            ByteArrayOutputStream frames = new ByteArrayOutputStream();
            frames.write("APIC".getBytes(StandardCharsets.US_ASCII));
            writeSize(frames, jpeg.length + 14, bits);
            frames.write(new byte[]{0, 0, 0});
            frames.write("image/jpeg".getBytes(StandardCharsets.US_ASCII));
            frames.write(new byte[]{0, 3, 0});
            frames.write(jpeg);
            copyFrames(tag, frames, bits);
            if (frames.size() > MAX_TAG) throw new IOException("Updated ID3 tag too large");
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(staged))) {
                out.write(new byte[]{'I','D','3',(byte)version,0,0});
                writeSize(out, frames.size(), 7);
                frames.writeTo(out);
                byte[] buffer = new byte[65536];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            }
        }
    }
}
