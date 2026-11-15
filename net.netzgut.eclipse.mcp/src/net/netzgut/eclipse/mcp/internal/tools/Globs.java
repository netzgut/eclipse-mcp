package net.netzgut.eclipse.mcp.internal.tools;

import java.util.List;

import org.jspecify.annotations.NullMarked;

/// Glob matching for the launch allowlist: `*` matches any run of characters, `?` exactly one.
/// Matching is case-sensitive and covers the whole name. Spaces around a pattern do not count.
@NullMarked
public final class Globs {

    /// Whether any of the patterns matches the name.
    public static boolean anyMatches(List<String> patterns, String name) {
        return patterns.stream().anyMatch(pattern -> matches(pattern, name));
    }

    /// Whether the pattern, without surrounding spaces, matches the whole name.
    ///
    /// Only the last `*` is ever retried: on a mismatch, the pattern resumes after it, one name
    /// character later. That bounds the work by the pattern length times the name length,
    /// never exponential.
    public static boolean matches(String pattern, String name) {
        String glob = pattern.strip();
        int p = 0;
        int n = 0;
        int star = -1;
        int resume = 0;
        while (n < name.length()) {
            if (p < glob.length() && (glob.charAt(p) == '?' || glob.charAt(p) == name.charAt(n))) {
                p++;
                n++;
            }
            else if (p < glob.length() && glob.charAt(p) == '*') {
                star = p;
                resume = n;
                p++;
            }
            else if (star >= 0) {
                p = star + 1;
                resume++;
                n = resume;
            }
            else {
                return false;
            }
        }
        while (p < glob.length() && glob.charAt(p) == '*') {
            p++;
        }

        return p == glob.length();
    }

    private Globs() {
        // Static functions only
    }
}
