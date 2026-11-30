package net.netzgut.eclipse.mcp.internal.eclipse.log;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Reads the Eclipse log file from a mark, or its end without one.
@NullMarked
public final class LogFile {

    /// The most bytes one read returns. Older text is left out.
    public static final int MAX_BYTES = 4 * 1024 * 1024;

    private LogFile() {
    }

    /// What one read found.
    ///
    /// @param text the text from the start position to the end of the file
    /// @param end the mark of the end of the file
    /// @param note why the read did not start where it was asked to, absent when it did
    public record Read(String text, LogMark end, @Nullable String note) {
    }

    /// Reads `file` from `mark` to its end. Without a mark, or with one that does not fit the file, it reads from the
    /// start. Either way it reads at most the last [#MAX_BYTES]. A missing file reads as empty.
    public static Read read(Path file, //
                            @Nullable LogMark mark) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = channel.size();
            byte[] head = bytes(channel, 0, (int) Math.min(size, LogMark.HEAD_BYTES));
            LogMark end = LogMark.at(size, head);

            long start = 0;
            @Nullable String note = null;
            if (mark != null) {
                if (mark.fits(size, head)) {
                    start = mark.offset();
                }
                else {
                    note = "The mark does not fit the log file, which was rotated or emptied since. Reading from its start.";
                }
            }

            if (size - start > MAX_BYTES) {
                start = size - MAX_BYTES;
                String cut = "Only the last %d MB of the log file were read.".formatted(MAX_BYTES / (1024 * 1024));
                note = note == null ? cut : note + " " + cut;
            }

            String text = new String(bytes(channel, start, (int) (size - start)), StandardCharsets.UTF_8);
            return new Read(text, end, note);
        }
        catch (NoSuchFileException _) {
            return new Read("", LogMark.START, null);
        }
    }

    private static byte[] bytes(FileChannel channel, //
                                long position,
                                int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, position + buffer.position());
            if (read < 0) {
                break;
            }
        }

        byte[] bytes = new byte[buffer.position()];
        buffer.flip();
        buffer.get(bytes);
        return bytes;
    }
}
