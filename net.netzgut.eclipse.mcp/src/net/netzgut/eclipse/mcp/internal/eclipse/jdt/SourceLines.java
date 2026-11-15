package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.core.JavaModelException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Line numbers and line texts of Java sources, cached per compilation unit or class file for one
/// call.
///
/// Lines are 1-based. A class file without attached source has no lines.
@NullMarked
public final class SourceLines {

    private record Source(String text, //
                          int[] starts) {
    }

    private final Map<ITypeRoot, @Nullable Source> sources = new HashMap<>();

    /// The line of a character offset, 0 when the source is unknown.
    public int line(ITypeRoot root, int offset) throws JavaModelException {
        Source source = source(root);
        if (source == null || offset < 0) {
            return 0;
        }

        return lineOf(source.starts(), offset);
    }

    /// The text of a line without its line break, absent when the source or the line is unknown.
    public @Nullable String text(ITypeRoot root, //
                                 int line) throws JavaModelException {
        Source source = source(root);
        if (source == null || line < 1 || line > source.starts().length) {
            return null;
        }

        int start = source.starts()[line - 1];
        int end = source.text().length();
        if (line < source.starts().length) {
            end = source.starts()[line];
        }

        return source.text() //
                     .substring(start, end) //
                     .stripTrailing();
    }

    /// The offset at which a line starts, -1 when the source or the line is unknown.
    public int start(ITypeRoot root, //
                     int line) throws JavaModelException {
        Source source = source(root);
        if (source == null || line < 1 || line > source.starts().length) {
            return -1;
        }

        return source.starts()[line - 1];
    }

    /// The number of lines, 0 when the source is unknown.
    public int count(ITypeRoot root) throws JavaModelException {
        Source source = source(root);
        if (source == null) {
            return 0;
        }

        return source.starts().length;
    }

    private @Nullable Source source(ITypeRoot root) throws JavaModelException {
        if (this.sources.containsKey(root)) {
            return this.sources.get(root);
        }

        String text = root.getSource();
        Source source = null;
        if (text != null) {
            source = new Source(text, starts(text));
        }

        this.sources.put(root, source);

        return source;
    }

    /// The offsets at which each line starts. `\r\n`, `\n` and `\r` end a line.
    static int[] starts(String text) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int idx = 0; idx < text.length(); idx++) {
            char c = text.charAt(idx);
            if (c == '\r' && idx + 1 < text.length() && text.charAt(idx + 1) == '\n') {
                idx++;
                starts.add(idx + 1);
            }
            else if (c == '\n' || c == '\r') {
                starts.add(idx + 1);
            }
        }

        return starts.stream() //
                     .mapToInt(Integer::intValue) //
                     .toArray();
    }

    static int lineOf(int[] starts, //
                      int offset) {
        int low = 0;
        int high = starts.length - 1;
        while (low < high) {
            int middle = (low + high + 1) >>> 1;
            if (starts[middle] <= offset) {
                low = middle;
            }
            else {
                high = middle - 1;
            }
        }

        return low + 1;
    }
}
