package net.netzgut.eclipse.mcp.internal.tools;

import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.NullMarked;

/// A unified diff of two texts, line by line, with three lines of context, as `diff -u` writes it.
///
/// Lines end at `\n` only. A `\r` before it is part of the line, so a change of line endings shows.
/// A last line without a newline is marked `\ No newline at end of file`. The lines between the
/// common head and tail are matched by their longest common subsequence. When that middle part is
/// too large to match, it is shown as removed and added in one block.
@NullMarked
public final class UnifiedDiff {

    static final int CONTEXT = 3;

    /// Above this many cells, the middle part is not matched line by line.
    static final long MAX_MATCH_CELLS = 4_000_000;

    private static final String NO_NEWLINE = "\\ No newline at end of file\n";

    /// A diff: the two headers and the hunks.
    ///
    /// @param oldPath the path in the `---` header
    /// @param newPath the path in the `+++` header
    public record Diff(String oldPath, //
                       String newPath,
                       List<Hunk> hunks) {

        public Diff {
            hunks = List.copyOf(hunks);
        }

        /// Whether the texts and the paths are equal.
        public boolean isEmpty() {
            return this.hunks.isEmpty() && this.oldPath.equals(this.newPath);
        }

        /// The two header lines.
        public String header() {
            return "--- " + this.oldPath + "\n+++ " + this.newPath + "\n";
        }

        /// The whole diff, empty when [#isEmpty].
        public String text() {
            if (isEmpty()) {
                return "";
            }

            StringBuilder text = new StringBuilder(header());
            this.hunks.forEach(hunk -> text.append(hunk.text()));

            return text.toString();
        }

        /// The number of added and removed lines.
        public int changedLines() {
            return this.hunks.stream() //
                             .mapToInt(Hunk::changedLines) //
                             .sum();
        }
    }

    /// One hunk.
    ///
    /// @param text the `@@` line and the hunk's lines, each ending with `\n`
    /// @param changedLines the number of added and removed lines
    public record Hunk(String text, //
                       int changedLines) {

        /// The number of lines of the text.
        public int lineCount() {
            return (int) this.text.chars() //
                                  .filter(c -> c == '\n') //
                                  .count();
        }
    }

    private enum Kind {
        SAME,
        REMOVED,
        ADDED
    }

    /// A line of a text, without its `\n`. `newline` is false only for a last line without one.
    private record Text(String content, //
                        boolean newline) {
    }

    private record Line(Kind kind, //
                        Text text,
                        int oldNumber,
                        int newNumber) {
    }

    /// The diff from `before` to `after`.
    ///
    /// @param oldPath the path in the `---` header
    /// @param newPath the path in the `+++` header, different from `oldPath` for a moved file
    public static Diff of(String oldPath, //
                          String newPath,
                          String before,
                          String after) {
        if (before.equals(after)) {
            return new Diff(oldPath, newPath, List.of());
        }

        List<Line> lines = compare(split(before), split(after));
        return new Diff(oldPath, //
                        newPath,
                        hunks(lines).stream() //
                                    .map(UnifiedDiff::hunk) //
                                    .toList());
    }

    private static List<Text> split(String text) {
        List<Text> lines = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = text.indexOf('\n', start);
            if (end < 0) {
                lines.add(new Text(text.substring(start), false));
                break;
            }

            lines.add(new Text(text.substring(start, end), true));

            start = end + 1;
        }

        return lines;
    }

    private static List<Line> compare(List<Text> old, //
                                      List<Text> changed) {
        int head = 0;
        while (head < old.size() && head < changed.size() && old.get(head).equals(changed.get(head))) {
            head++;
        }

        int tail = 0;
        while (tail < old.size() - head
               && tail < changed.size() - head
               && old.get(old.size() - 1 - tail).equals(changed.get(changed.size() - 1 - tail))) {
            tail++;
        }

        List<Line> lines = new ArrayList<>();
        for (int idx = 0; idx < head; idx++) {
            lines.add(new Line(Kind.SAME, old.get(idx), idx + 1, idx + 1));
        }

        lines.addAll(middle(old.subList(head, old.size() - tail), changed.subList(head, changed.size() - tail), head));
        for (int idx = tail; idx > 0; idx--) {
            int oldIndex = old.size() - idx;
            int newIndex = changed.size() - idx;
            lines.add(new Line(Kind.SAME, old.get(oldIndex), oldIndex + 1, newIndex + 1));
        }

        return lines;
    }

    /// The middle part, matched by the longest common subsequence or, when too large, replaced as
    /// a block.
    private static List<Line> middle(List<Text> old, //
                                     List<Text> changed,
                                     int offset) {
        List<Line> lines = new ArrayList<>();
        int n = old.size();
        int m = changed.size();
        if ((long) n * m > MAX_MATCH_CELLS) {
            for (int i = 0; i < n; i++) {
                lines.add(new Line(Kind.REMOVED, old.get(i), offset + i + 1, 0));
            }

            for (int j = 0; j < m; j++) {
                lines.add(new Line(Kind.ADDED, changed.get(j), 0, offset + j + 1));
            }

            return lines;
        }

        int[][] common = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                if (old.get(i).equals(changed.get(j))) {
                    common[i][j] = common[i + 1][j + 1] + 1;
                }
                else {
                    common[i][j] = Math.max(common[i + 1][j], common[i][j + 1]);
                }
            }
        }

        int i = 0;
        int j = 0;
        while (i < n || j < m) {
            if (i < n && j < m && old.get(i).equals(changed.get(j))) {
                lines.add(new Line(Kind.SAME, old.get(i), offset + i + 1, offset + j + 1));
                i++;
                j++;
            }
            else if (j == m || (i < n && common[i + 1][j] >= common[i][j + 1])) {
                lines.add(new Line(Kind.REMOVED, old.get(i), offset + i + 1, 0));
                i++;
            }
            else {
                lines.add(new Line(Kind.ADDED, changed.get(j), 0, offset + j + 1));
                j++;
            }
        }

        return lines;
    }

    /// Groups the changed lines with their context; changes closer than twice the context share
    /// a hunk.
    private static List<List<Line>> hunks(List<Line> lines) {
        List<List<Line>> hunks = new ArrayList<>();
        int index = 0;
        while (index < lines.size()) {
            if (lines.get(index).kind() == Kind.SAME) {
                index++;
                continue;
            }

            int start = Math.max(0, index - CONTEXT);
            int end = index;
            int sameRun = 0;
            while (end < lines.size() && sameRun <= 2 * CONTEXT) {
                if (lines.get(end).kind() == Kind.SAME) {
                    sameRun++;
                }
                else {
                    sameRun = 0;
                }
                end++;
            }

            int trailing = Math.max(0, sameRun - CONTEXT);
            end = end - trailing;
            hunks.add(lines.subList(start, end));
            index = end;
        }

        return hunks;
    }

    private static Hunk hunk(List<Line> lines) {
        int oldStart = 0;
        int newStart = 0;
        int oldCount = 0;
        int newCount = 0;
        int changed = 0;

        for (Line line : lines) {
            if (line.kind() != Kind.SAME) {
                changed++;
            }

            if (line.kind() != Kind.ADDED) {
                oldCount++;
                if (oldStart == 0) {
                    oldStart = line.oldNumber();
                }
            }

            if (line.kind() != Kind.REMOVED) {
                newCount++;
                if (newStart == 0) {
                    newStart = line.newNumber();
                }
            }
        }

        StringBuilder text = new StringBuilder();
        text.append("@@ -") //
            .append(range(oldStart, oldCount)) //
            .append(" +") //
            .append(range(newStart, newCount)) //
            .append(" @@\n");

        for (Line line : lines) {
            char prefix = switch (line.kind()) {
                case SAME -> ' ';
                case REMOVED -> '-';
                case ADDED -> '+';
            };

            text.append(prefix).append(line.text().content()).append('\n');

            if (line.text().newline() == false) {
                text.append(NO_NEWLINE);
            }
        }

        return new Hunk(text.toString(), changed);
    }

    /// `start,count` as `diff -u` writes it. A side without lines only occurs in a hunk without
    /// context, at the start of an empty text, and is written `0,0`.
    private static String range(int start, int count) {
        if (count == 0) {
            return "0,0";
        }

        return start + "," + count;
    }

    private UnifiedDiff() {
        // Static functions only
    }
}
