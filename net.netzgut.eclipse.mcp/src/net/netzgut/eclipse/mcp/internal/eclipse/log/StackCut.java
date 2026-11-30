package net.netzgut.eclipse.mcp.internal.eclipse.log;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.NullMarked;

/// Cuts the frames of a stack trace, keeping the line of every throwable.
@NullMarked
final class StackCut {

    /// Java's line for the frames a cause shares with the throwable it caused.
    private static final Pattern COMMON_FRAMES = Pattern.compile("\\.\\.\\. (\\d{1,9}) more");

    private StackCut() {
    }

    /// The lines of `stack` with at most `frames` frames per throwable. Each throwable starts a new count, so a cause
    /// stays visible. Cut frames are replaced by `... N more frames`.
    static List<String> cut(List<String> stack, //
                            int frames) {
        List<String> kept = new ArrayList<>();
        int seen = 0;
        int dropped = 0;
        for (String line : stack) {
            String stripped = line.strip();
            Matcher common = COMMON_FRAMES.matcher(stripped);
            if (common.matches()) {
                if (dropped > 0) {
                    dropped += Integer.parseInt(common.group(1));
                    continue;
                }
            }
            else if (stripped.startsWith("at ")) {
                seen++;
                if (seen > frames) {
                    dropped++;
                    continue;
                }
            }
            else {
                addDropped(kept, dropped);
                seen = 0;
                dropped = 0;
            }

            kept.add(line);
        }

        addDropped(kept, dropped);
        return kept;
    }

    private static void addDropped(List<String> kept, //
                                   int dropped) {
        if (dropped > 0) {
            kept.add("\t... %d more frames".formatted(dropped));
        }
    }
}
