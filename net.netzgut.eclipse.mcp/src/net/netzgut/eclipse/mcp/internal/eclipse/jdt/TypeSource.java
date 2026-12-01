package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Pure: the declaration of a new type and the imports it needs.
@NullMarked
public final class TypeSource {

    /// The kinds of type that can be created.
    public enum Kind {
        CLASS("class"),
        INTERFACE("interface"),
        RECORD("record"),
        ENUM("enum"),
        ANNOTATION("@interface");

        private final String keyword;

        Kind(String keyword) {
            this.keyword = keyword;
        }

        /// The kind of a name as tools take it, such as `record`; absent for an unknown one.
        public static @Nullable Kind of(String name) {
            for (Kind kind : values()) {
                if (kind.name().equalsIgnoreCase(name)) {
                    return kind;
                }
            }

            return null;
        }

        public String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /// The modifiers a top-level type may have.
    public static final Set<String> MODIFIERS = Set.of("public", "abstract", "final", "sealed", "non-sealed", "strictfp");

    /// Pairs of modifiers that a type cannot have together.
    private static final List<List<String>> EXCLUSIVE = List.of(List.of("abstract", "final"),
                                                                List.of("final", "sealed"),
                                                                List.of("final", "non-sealed"),
                                                                List.of("sealed", "non-sealed"));

    /// A type to declare.
    ///
    /// @param packageName the package, empty for the default package
    /// @param simpleName the name without the package
    /// @param modifiers in the order written, `public` when empty
    /// @param superclass a qualified or simple name, with type arguments if any; absent without one
    /// @param interfaces qualified or simple names, with type arguments if any
    public record Request(Kind kind,
                          String packageName,
                          String simpleName,
                          List<String> modifiers,
                          @Nullable String superclass,
                          List<String> interfaces) {

        public Request {
            modifiers = List.copyOf(modifiers);
            interfaces = List.copyOf(interfaces);
        }
    }

    /// What to write.
    ///
    /// @param declaration the type declaration with an empty body, its supertypes by simple name where imported
    /// @param imports the qualified names to import, sorted
    public record Declaration(String declaration, List<String> imports) {

        public Declaration {
            imports = List.copyOf(imports);
        }
    }

    private TypeSource() {
    }

    /// What is wrong with `request`, one message per problem. Empty when it can be declared.
    public static List<String> problems(Request request) {
        List<String> problems = new ArrayList<>();
        for (String modifier : request.modifiers()) {
            if (MODIFIERS.contains(modifier) == false) {
                problems.add("Modifier %s is not allowed on a top-level type. Allowed: %s."
                                                                                       .formatted(modifier,
                                                                                                  String.join(", ",
                                                                                                              MODIFIERS.stream()
                                                                                                                       .sorted()
                                                                                                                       .toList())));
            }
        }

        problems.addAll(conflicts(request.kind(), request.modifiers()));

        if (request.superclass() != null && request.kind() != Kind.CLASS) {
            problems.add("Only a class has a superclass; a %s does not.".formatted(request.kind().label()));
        }

        if (request.kind() == Kind.ANNOTATION && request.interfaces().isEmpty() == false) {
            problems.add("An annotation implements no interfaces.");
        }

        return problems;
    }

    /// The modifiers that are written twice, exclude each other, or do not fit the kind of type.
    private static List<String> conflicts(Kind kind, //
                                          List<String> modifiers) {
        List<String> problems = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String modifier : modifiers) {
            if (seen.add(modifier) == false) {
                problems.add("%s is written twice.".formatted(modifier));
            }
        }

        Set<String> excluded = switch (kind) {
            case CLASS -> Set.of();
            case INTERFACE -> Set.of("final");
            case ANNOTATION -> Set.of("final", "sealed", "non-sealed");
            case ENUM -> Set.of("abstract", "final", "sealed", "non-sealed");
            case RECORD -> Set.of("abstract", "sealed", "non-sealed");
        };
        String article = kind == Kind.INTERFACE || kind == Kind.ANNOTATION || kind == Kind.ENUM ? "An" : "A";
        for (String modifier : seen) {
            if (excluded.contains(modifier)) {
                problems.add("%s %s cannot be %s.".formatted(article, kind.label(), modifier));
            }
        }

        for (List<String> pair : EXCLUSIVE) {
            if (seen.containsAll(pair)) {
                problems.add("%s and %s exclude each other.".formatted(pair.getFirst(), pair.getLast()));
            }
        }

        return problems;
    }

    /// The declaration of `request`. Call [#problems] first.
    ///
    /// @param lineDelimiter the line delimiter of the project
    public static Declaration declare(Request request, //
                                      String lineDelimiter) {
        Set<String> imports = new LinkedHashSet<>();
        Set<String> simpleNames = new LinkedHashSet<>();
        simpleNames.add(request.simpleName());

        StringBuilder text = new StringBuilder();
        List<String> modifiers = request.modifiers().isEmpty() ? List.of("public") : request.modifiers();
        text.append(String.join(" ", modifiers)).append(' ').append(request.kind().keyword).append(' ').append(request.simpleName());
        if (request.kind() == Kind.RECORD) {
            text.append("()");
        }

        String superclass = request.superclass();
        if (superclass != null) {
            text.append(" extends ").append(reference(superclass, request.packageName(), imports, simpleNames));
        }

        if (request.interfaces().isEmpty() == false) {
            text.append(request.kind() == Kind.INTERFACE ? " extends " : " implements ");
            List<String> names = new ArrayList<>();
            for (String name : request.interfaces()) {
                names.add(reference(name, request.packageName(), imports, simpleNames));
            }
            text.append(String.join(", ", names));
        }

        text.append(" {").append(lineDelimiter).append('}').append(lineDelimiter);
        return new Declaration(text.toString(), imports.stream().sorted().toList());
    }

    /// How the declaration names a type: by simple name with an import, or as written when that would clash or is
    /// not needed.
    private static String reference(String written, //
                                    String packageName,
                                    Set<String> imports,
                                    Set<String> simpleNames) {
        String name = written.strip();
        int arguments = name.indexOf('<');
        String raw = arguments < 0 ? name : name.substring(0, arguments);
        String rest = arguments < 0 ? "" : name.substring(arguments);

        int dot = raw.lastIndexOf('.');
        if (dot < 0) {
            return name;
        }

        String qualifier = raw.substring(0, dot);
        String simple = raw.substring(dot + 1);
        if (qualifier.equals("java.lang") || qualifier.equals(packageName)) {
            return simpleNames.add(simple) ? simple + rest : name;
        }

        if (imports.contains(raw)) {
            return simple + rest;
        }

        if (simpleNames.add(simple) == false) {
            return name;
        }

        imports.add(raw);
        return simple + rest;
    }
}
