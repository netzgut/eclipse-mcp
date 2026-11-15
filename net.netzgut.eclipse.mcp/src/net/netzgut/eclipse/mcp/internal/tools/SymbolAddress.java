package net.netzgut.eclipse.mcp.internal.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// How a call names a Java symbol: a name on a line of a file, or a qualified name.
///
/// - [AtLine]: `path`, `line` and `name`, plus `column` when the name occurs more than once on the
///   line.
/// - [Qualified]: `symbol`, such as `com.x.Foo`, `com.x.Foo#bar`, `com.x.Foo#bar(String, int)` or
///   `com.x.Foo#count` for a field. A type without a package is looked up by its simple name.
@NullMarked
public sealed interface SymbolAddress {

    /// The input schema properties of a symbol address, to splice into a tool's schema.
    String SCHEMA_PROPERTIES =
        """
            "symbol": {"type": "string",
                       "description": "Qualified name, such as com.x.Foo, com.x.Foo#bar, com.x.Foo#bar(String, int) or com.x.Foo#field. Alternative to path, line and name"},
            "path": {"type": "string", "description": "File containing the symbol; absolute client path or /project/... path"},
            "line": {"type": "integer", "minimum": 1, "description": "1-based line on which the name occurs"},
            "name": {"type": "string", "description": "The symbol's name as written on that line, such as greet"},
            "column": {"type": "integer", "minimum": 1,
                       "description": "A column within the name, only needed when the name occurs twice on the line. 1-based character index in the line; a tab counts as one"}""";

    /// A name on a line of a file.
    ///
    /// @param column 1-based, absent unless the name occurs more than once on the line
    record AtLine(String path, //
                  int line,
                  String name,
                  @Nullable Integer column)
        implements
            SymbolAddress {
    }

    /// A qualified name.
    ///
    /// @param type dot-separated, with nested types separated by dots as well
    /// @param member a method, constructor or field name, absent for the type itself
    /// @param parameters parameter types of a method, absent when any overload matches
    record Qualified(String type, //
                     @Nullable String member,
                     @Nullable List<String> parameters)
        implements
            SymbolAddress {

        public Qualified {
            if (parameters != null) {
                parameters = List.copyOf(parameters);
            }
        }
    }

    Pattern TYPE_NAME  = Pattern.compile("[\\p{L}_$][\\p{L}\\p{N}_$]*(\\.[\\p{L}_$][\\p{L}\\p{N}_$]*)*");
    Pattern IDENTIFIER = Pattern.compile("[\\p{L}_$][\\p{L}\\p{N}_$]*");

    /// The address in the arguments of a tool whose schema contains [#SCHEMA_PROPERTIES].
    ///
    /// @throws ToolFailure when neither form is complete, or both are given
    static SymbolAddress from(Arguments arguments) throws ToolFailure {
        String symbol = arguments.optionalString("symbol");
        String path = arguments.optionalString("path");
        Integer line = arguments.optionalInteger("line");
        String name = arguments.optionalString("name");
        if (symbol != null) {
            if (path != null || line != null || name != null) {
                throw new ToolFailure("Pass either symbol, or path, line and name; not both.");
            }
            return parse(symbol);
        }

        if (path == null || line == null || name == null) {
            throw new ToolFailure("Name the symbol with symbol, such as com.x.Foo#bar(String), or with path, line "
                                  + "and name.");
        }

        return new AtLine(path, //
                          line,
                          name.strip(),
                          arguments.optionalInteger("column"));
    }

    /// Parses a qualified name such as `com.x.Foo#bar(String, int)`.
    ///
    /// @throws ToolFailure when the text is not a qualified name
    static Qualified parse(String text) throws ToolFailure {
        String trimmed = text.strip();
        int hash = trimmed.indexOf('#');
        String type = trimmed;
        String member = null;
        List<String> parameters = null;
        if (hash >= 0) {
            type = trimmed.substring(0, hash);
            String rest = trimmed.substring(hash + 1).strip();
            int open = rest.indexOf('(');
            member = rest;
            if (open >= 0) {
                if (rest.endsWith(")") == false) {
                    throw new ToolFailure(malformed(text));
                }
                member = rest.substring(0, open).strip();
                parameters = parameters(rest.substring(open + 1, rest.length() - 1));
            }

            if (IDENTIFIER.matcher(member).matches() == false) {
                throw new ToolFailure(malformed(text));
            }
        }

        type = type.strip().replace('$', '.');
        if (TYPE_NAME.matcher(type).matches() == false) {
            throw new ToolFailure(malformed(text));
        }

        return new Qualified(type, //
                             member,
                             parameters);
    }

    /// The 1-based columns at which `name` occurs on `line` as a whole identifier.
    static List<Integer> occurrences(String line, //
                                     String name) {
        List<Integer> columns = new ArrayList<>();
        if (name.isEmpty()) {
            return columns;
        }

        int from = 0;
        while (true) {
            int index = line.indexOf(name, from);
            if (index < 0) {
                return columns;
            }

            int end = index + name.length();
            boolean startsWord = index == 0 || Character.isJavaIdentifierPart(line.charAt(index - 1)) == false;
            boolean endsWord = end == line.length() || Character.isJavaIdentifierPart(line.charAt(end)) == false;
            if (startsWord && endsWord) {
                columns.add(index + 1);
            }

            from = index + 1;
        }
    }

    /// A parameter type reduced for comparison: no whitespace, no type arguments, no package,
    /// varargs as an array. `java.util.List<String>...` becomes `List[]`.
    static String simpleType(String type) {
        StringBuilder erased = new StringBuilder();
        int depth = 0;
        for (char c : type.toCharArray()) {
            if (c == '<') {
                depth++;
            }
            else if (c == '>') {
                depth--;
            }
            else if (depth == 0 && Character.isWhitespace(c) == false) {
                erased.append(c);
            }
        }

        String text = erased.toString().replace("...", "[]");
        int arrays = text.indexOf('[');
        String base = text;
        String suffix = "";
        if (arrays >= 0) {
            base = text.substring(0, arrays);
            suffix = text.substring(arrays);
        }

        int dot = Math.max(base.lastIndexOf('.'), base.lastIndexOf('$'));

        return base.substring(dot + 1) + suffix;
    }

    private static List<String> parameters(String text) {
        if (text.isBlank()) {
            return List.of();
        }

        List<String> parameters = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int idx = 0; idx < text.length(); idx++) {
            char c = text.charAt(idx);
            if (c == '<') {
                depth++;
            }
            else if (c == '>') {
                depth--;
            }
            else if (c == ',' && depth == 0) {
                parameters.add(text.substring(start, idx));
                start = idx + 1;
            }
        }

        parameters.add(text.substring(start));

        return parameters.stream() //
                         .map(String::strip) //
                         .toList();
    }

    private static String malformed(String text) {
        return "Not a qualified name: \"%s\". Expected com.x.Foo, com.x.Foo#bar, com.x.Foo#bar(String, int) or %s.".formatted(text,
                                                                                                                              "com.x.Foo#field");
    }
}
