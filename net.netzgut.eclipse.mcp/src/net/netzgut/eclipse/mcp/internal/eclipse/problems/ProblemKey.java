package net.netzgut.eclipse.mcp.internal.eclipse.problems;

import org.jspecify.annotations.NullMarked;

/// The identity of a problem across edits.
///
/// It leaves out the line number, so a problem on a line that an edit moved stays the same problem.
///
/// @param path the workspace path of the file
/// @param problemId the compiler's problem id, or the marker type for a problem without one
/// @param message the problem's message
/// @param lineText the text of the problem's line, trimmed; empty for a problem without a line
@NullMarked
public record ProblemKey(String path, String problemId, String message, String lineText) {
}
