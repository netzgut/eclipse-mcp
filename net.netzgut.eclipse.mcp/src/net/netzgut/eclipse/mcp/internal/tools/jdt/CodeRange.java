package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// The code `extract_code` names: a text that occurs exactly once within a range of lines.
///
/// Any run of whitespace in the text matches any run of whitespace in the source, so a statement that spans several
/// lines can be given on one. Leading and trailing whitespace is ignored.
///
/// @param offset the 0-based offset of the code in the source
/// @param length the length of the code in the source
@NullMarked
record CodeRange(int offset, int length) {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern LINE_BREAK = Pattern.compile("\r\n|\r|\n");

    /// Finds `text` within the lines from `startLine` to `endLine`, both 1-based and included.
    ///
    /// @throws ToolFailure when the lines are no range in the source, or the text is blank, missing or there twice; the
    ///                     message shows the lines as they are now
    static CodeRange find(String source, //
                          int startLine,
                          int endLine,
                          String text) throws ToolFailure {
        List<Integer> starts = lineStarts(source);
        int lineCount = starts.size();
        if (startLine < 1 || startLine > endLine || endLine > lineCount) {
            throw new ToolFailure("The file has %d lines; lines %d to %d are no range in it.".formatted(lineCount,
                                                                                                        startLine,
                                                                                                        endLine));
        }

        String stripped = text.strip();
        if (stripped.isEmpty()) {
            throw new ToolFailure("text is blank. Give the exact code to extract.");
        }

        int from = starts.get(startLine - 1);
        int to = endLine < lineCount ? starts.get(endLine) : source.length();
        Matcher matcher = pattern(stripped).matcher(source).region(from, to);
        if (matcher.find() == false) {
            throw new ToolFailure("The text is not in lines %d to %d. %s".formatted(startLine,
                                                                                   endLine,
                                                                                   lines(source, from, to, startLine)));
        }

        CodeRange found = new CodeRange(matcher.start(), matcher.end() - matcher.start());
        if (matcher.find()) {
            throw new ToolFailure(("The text occurs more than once in lines %d to %d. Narrow the lines or give more "
                                   + "of the code. %s").formatted(startLine,
                                                                  endLine,
                                                                  lines(source, from, to, startLine)));
        }

        return found;
    }

    private static Pattern pattern(String text) {
        String regex = Arrays.stream(WHITESPACE.split(text)) //
                             .map(Pattern::quote)
                             .collect(Collectors.joining("\\s+"));
        return Pattern.compile(regex);
    }

    /// The offset at which each line starts. A source that ends with a line break has no empty line after it.
    private static List<Integer> lineStarts(String source) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        Matcher matcher = LINE_BREAK.matcher(source);
        while (matcher.find()) {
            if (matcher.end() < source.length()) {
                starts.add(matcher.end());
            }
        }

        return starts;
    }

    private static String lines(String source, //
                                int from,
                                int to,
                                int firstLine) {
        String[] lines = LINE_BREAK.split(source.substring(from, to), -1);
        int count = lines.length;
        if (count > 1 && lines[count - 1].isEmpty()) {
            count--;
        }

        StringBuilder text = new StringBuilder("The lines are now:");
        for (int index = 0; index < count; index++) {
            text.append('\n').append(firstLine + index).append(": ").append(lines[index]);
        }

        return text.toString();
    }
}
