package net.netzgut.eclipse.mcp.internal.eclipse.log;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.CRC32;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// A position in the log file, and what identifies the file.
///
/// The token is self-contained, so the server keeps no state for it. The CRC covers the first bytes of the file, up to
/// [#HEAD_BYTES] but never past the offset, so a file that grows keeps its CRC. A rotated file starts with another
/// `!SESSION` line and gets another CRC.
///
/// @param offset the byte offset in the file
/// @param crc the CRC32 of the file's first `min(offset, HEAD_BYTES)` bytes
@NullMarked
public record LogMark(long offset, long crc) {

    /// The number of bytes at the start of the file that identify it.
    public static final int HEAD_BYTES = 256;

    private static final String VERSION   = "v1";
    private static final String SEPARATOR = ":";

    /// The mark of a missing or empty file.
    public static final LogMark START = new LogMark(0, crc(new byte[0], 0));

    /// The mark at `offset` of a file that starts with `head`.
    ///
    /// @param head at least the first `min(offset, HEAD_BYTES)` bytes of the file
    public static LogMark at(long offset, //
                             byte[] head) {
        return new LogMark(offset, crc(head, headLength(offset)));
    }

    /// The number of bytes at the start of the file the CRC of a mark at `offset` covers.
    public static int headLength(long offset) {
        return (int) Math.min(offset, HEAD_BYTES);
    }

    /// Whether this mark belongs to a file of `size` bytes that starts with `head`.
    ///
    /// @param head at least the first `min(offset, HEAD_BYTES)` bytes of the file, or all of a shorter file
    public boolean fits(long size, //
                        byte[] head) {
        int length = headLength(this.offset);
        if (size < this.offset || head.length < length) {
            return false;
        }

        return crc(head, length) == this.crc;
    }

    /// The token for this mark.
    public String token() {
        String text = VERSION + SEPARATOR + this.offset + SEPARATOR + this.crc;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /// The mark of a token, absent when this server did not hand it out.
    public static @Nullable LogMark decode(String token) {
        try {
            String text = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            String[] parts = text.split(SEPARATOR, -1);
            if (parts.length != 3 || parts[0].equals(VERSION) == false) {
                return null;
            }

            long offset = Long.parseLong(parts[1]);
            long crc = Long.parseLong(parts[2]);
            if (offset < 0 || crc < 0 || crc > 0xFFFF_FFFFL) {
                return null;
            }

            return new LogMark(offset, crc);
        }
        catch (IllegalArgumentException _) {
            // NumberFormatException is an IllegalArgumentException
            return null;
        }
    }

    private static long crc(byte[] bytes, //
                            int length) {
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, length);
        return crc.getValue();
    }
}
