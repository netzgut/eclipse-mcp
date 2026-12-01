package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Pure: a member as an agent writes it, such as `run`, `compareTo(Object)` or `(String, int)`, and whether a member
/// matches it.
///
/// @param name the name; empty when only the parameters are written, as for a constructor
/// @param parameters the parameter types as written, without type arguments; absent when no parentheses are written,
///            which matches any parameters
@NullMarked
public record MemberPattern(String name, @Nullable List<String> parameters) {

    public MemberPattern {
        parameters = parameters == null ? null : List.copyOf(parameters);
    }

    /// The pattern of `text`, such as `equals(java.lang.Object)` or `(String...)`.
    public static MemberPattern parse(String text) {
        String written = text.strip();
        int open = written.indexOf('(');
        if (open < 0) {
            return new MemberPattern(written, null);
        }

        int close = written.lastIndexOf(')');
        String inside = close > open ? written.substring(open + 1, close) : written.substring(open + 1);
        List<String> parameters = new ArrayList<>();
        for (String parameter : split(inside)) {
            parameters.add(erase(parameter));
        }

        return new MemberPattern(written.substring(0, open).strip(), parameters);
    }

    /// Whether a member of `name` with the parameter types `qualifiedParameters` matches. A written type matches its
    /// qualified name, or any suffix of it after a dot, so `String` and `lang.String` both match `java.lang.String`.
    ///
    /// @param qualifiedParameters the erased, qualified parameter types, such as `java.lang.String[]` or `int`
    public boolean matches(String name, //
                           List<String> qualifiedParameters) {
        if (this.name.isEmpty() == false && this.name.equals(name) == false) {
            return false;
        }

        List<String> written = this.parameters;
        if (written == null) {
            return true;
        }

        if (written.size() != qualifiedParameters.size()) {
            return false;
        }

        for (int index = 0; index < written.size(); index++) {
            if (sameType(written.get(index), qualifiedParameters.get(index)) == false) {
                return false;
            }
        }

        return true;
    }

    /// The pattern with every parameter type reduced to its simple name, to match the unresolved types of a source
    /// method, such as `String` for `java.lang.String`.
    public MemberPattern simple() {
        List<String> written = this.parameters;
        if (written == null) {
            return this;
        }

        return new MemberPattern(this.name, written.stream().map(type -> type.substring(type.lastIndexOf('.') + 1)).toList());
    }

    /// The pattern as written back, such as `equals(Object)`.
    public String text() {
        List<String> written = this.parameters;
        return written == null ? this.name : this.name + "(" + String.join(", ", written) + ")";
    }

    private static boolean sameType(String written, //
                                    String qualified) {
        return qualified.equals(written) || qualified.endsWith("." + written);
    }

    /// The parameters of a list, split at the commas outside type arguments.
    private static List<String> split(String inside) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int index = 0; index < inside.length(); index++) {
            char character = inside.charAt(index);
            if (character == '<') {
                depth++;
            }
            else if (character == '>') {
                depth--;
            }
            else if (character == ',' && depth == 0) {
                parts.add(inside.substring(start, index));
                start = index + 1;
            }
        }

        String last = inside.substring(start);
        if (last.isBlank() == false || parts.isEmpty() == false) {
            parts.add(last);
        }

        return parts;
    }

    /// A written type without type arguments, annotations or spaces; varargs become an array.
    private static String erase(String parameter) {
        StringBuilder raw = new StringBuilder();
        int depth = 0;
        for (char character : parameter.strip().toCharArray()) {
            if (character == '<') {
                depth++;
            }
            else if (character == '>') {
                depth--;
            }
            else if (depth == 0) {
                raw.append(character);
            }
        }

        StringBuilder type = new StringBuilder();
        for (String token : raw.toString().strip().split("\\s+")) {
            if (token.startsWith("@") == false) {
                type.append(token);
            }
        }

        return type.toString().replace("...", "[]");
    }
}
