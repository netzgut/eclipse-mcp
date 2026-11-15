package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IInitializer;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.ILocalVariable;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.ISourceRange;
import org.eclipse.jdt.core.ISourceReference;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeParameter;
import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.Signature;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.paths.Location;
import net.netzgut.eclipse.mcp.internal.paths.PathMapper;

/// Names, kinds and locations of Java elements as the tools report them.
///
/// The qualified name has the form [net.netzgut.eclipse.mcp.internal.tools.SymbolAddress] accepts,
/// so a result can be passed back as `symbol`.
@NullMarked
public final class JavaElements {

    /// Where an element is.
    ///
    /// @param place a source file, or the archive of a library type; absent when unknown
    /// @param entry the class file inside the archive, such as `java/util/List.class`; absent for a
    ///            source
    /// @param clientPath false when `place` is a path on the Eclipse host that no mapping covers
    public record Where(@Nullable Location place, //
                        @Nullable String entry,
                        boolean clientPath) {

        static final Where UNKNOWN = new Where(null, null, true);
    }

    /// An element as reported.
    ///
    /// @param symbol the qualified name to pass back as `symbol`; absent when it would not find the
    ///            element again
    /// @param name the name to pass back with path, line and column when `symbol` is absent; absent
    ///            without a name
    /// @param line 1-based line of the element's name, 0 when the source is unknown
    /// @param column 1-based character index of the name in its line, 0 when unknown
    public record Located(String kind,
                          String qualifiedName,
                          String signature,
                          Where where,
                          int line,
                          int column,
                          boolean binary,
                          @Nullable String symbol,
                          @Nullable String name) {

        /// The place, absent when the element has none.
        public @Nullable Location place() {
            return this.where.place();
        }

        /// The path in the best known form, absent when the element has none.
        public @Nullable String path() {
            Location place = place();
            if (place == null) {
                return null;
            }

            return place.path();
        }

        /// `path:line`, or the path alone without a line.
        public String location() {
            String where = path();
            if (where == null) {
                where = "(unknown location)";
            }

            if (this.line > 0) {
                return where + ":" + this.line;
            }

            return where;
        }

        /// The element as structured content.
        public JsonObject json() {
            JsonObject json = new JsonObject();
            json.addProperty("kind", this.kind);
            json.addProperty("qualifiedName", this.qualifiedName);
            json.addProperty("signature", this.signature);

            Location place = place();
            if (place != null) {
                place.addTo(json);
            }

            if (this.where.entry() != null) {
                json.addProperty("entry", this.where.entry());
            }

            if (this.where.clientPath() == false) {
                json.addProperty("clientPath", false);
            }

            if (this.line > 0) {
                json.addProperty("line", this.line);
            }

            if (this.symbol != null) {
                json.addProperty("symbol", this.symbol);
            }
            else if (this.name != null && this.column > 0) {
                json.addProperty("name", this.name);
                json.addProperty("column", this.column);
            }

            if (this.binary) {
                json.addProperty("library", true);
            }

            return json;
        }
    }

    /// The JSON schema of [Located#json], to splice into an output schema.
    public static final String SCHEMA = """
        {"type": "object", "properties": {"kind": {"type": "string"},
         "qualifiedName": {"type": "string", "description": "For display; pass symbol back, not this"},
         "signature": {"type": "string"}, %s,
         "entry": {"type": "string", "description": "Class file inside the library archive at path"},
         "clientPath": {"type": "boolean", "description": "false when path is a path on the Eclipse host"},
         "line": {"type": "integer"},
         "symbol": {"type": "string", "description": "Pass back as symbol to address this element"},
         "name": {"type": "string", "description": "Without symbol: pass back with path, line and column"},
         "column": {"type": "integer", "description": "1-based character index in the line; a tab counts as one"},
         "library": {"type": "boolean"}}, "required": ["kind", "qualifiedName", "signature"]}"""
                                                                                                .formatted(Location.SCHEMA_PROPERTIES);

    /// The open Java projects of the workspace.
    public static IJavaProject[] javaProjects() throws JavaModelException {
        return Arrays.stream(JavaCore.create(ResourcesPlugin.getWorkspace().getRoot()).getJavaProjects()) //
                     .filter(project -> project.getProject().isOpen()) //
                     .toArray(IJavaProject[]::new);
    }

    /// Describes an element with the location of its name.
    public static Located locate(IJavaElement element, //
                                 PathContext paths,
                                 SourceLines lines) throws JavaModelException {
        int offset = -1;
        if (element instanceof ISourceReference reference) {
            offset = nameOffset(reference);
        }
        return locateAt(element, offset, paths, lines);
    }

    /// Describes an element with the location of an offset in its source, such as a search match.
    public static Located locateAt(IJavaElement element,
                                   int offset,
                                   PathContext paths,
                                   SourceLines lines) throws JavaModelException {
        ITypeRoot root = typeRoot(element);
        int line = 0;
        int column = 0;
        if (root != null && offset >= 0) {
            line = lines.line(root, offset);
            column = offset - lines.start(root, line) + 1;
        }
        String name = element.getElementName();
        return new Located(kind(element),
                           qualifiedName(element),
                           signature(element),
                           where(element, paths),
                           line,
                           column,
                           isBinary(element),
                           roundTrips(element) ? qualifiedName(element) : null,
                           name.isEmpty() ? null : name);
    }

    /// Whether [#qualifiedName] finds the element again when passed as `symbol`: a named type that
    /// is neither local nor anonymous, or a field or method of one. Not a lambda, initializer,
    /// variable or type parameter.
    public static boolean roundTrips(IJavaElement element) {
        try {
            return switch (element) {
                case IType type -> type.isAnonymous() == false
                                   && type.isLocal() == false
                                   && type.isLambda() == false
                                   && (type.getDeclaringType() == null || roundTrips(type.getDeclaringType()));

                case IMethod method -> method.isLambdaMethod() == false
                                       && method.getDeclaringType() != null
                                       && roundTrips(method.getDeclaringType());

                case IField field -> field.getDeclaringType() != null && roundTrips(field.getDeclaringType());

                default -> false;
            };
        }
        catch (JavaModelException _) {
            return false;
        }
    }

    /// The compilation unit or class file of an element, absent for a project, a package or
    /// a library.
    public static @Nullable ITypeRoot typeRoot(IJavaElement element) {
        if (element instanceof ITypeRoot root) {
            return root;
        }

        IJavaElement unit = element.getAncestor(IJavaElement.COMPILATION_UNIT);
        if (unit == null) {
            unit = element.getAncestor(IJavaElement.CLASS_FILE);
        }

        if (unit instanceof ITypeRoot root) {
            return root;
        }

        return null;
    }

    /// The source range of an element, absent when it has no source.
    public static @Nullable ISourceRange sourceRange(IJavaElement element) throws JavaModelException {
        if (element instanceof ISourceReference reference) {
            ISourceRange range = reference.getSourceRange();
            if (range != null && range.getOffset() >= 0) {
                return range;
            }
        }

        return null;
    }

    /// The qualified name: `com.x.Foo`, `com.x.Foo#bar(String, int)` or `com.x.Foo#field`. A local
    /// variable or type parameter is named within its declaring member, such as
    /// `com.x.Foo#bar(String) who`.
    public static String qualifiedName(IJavaElement element) {
        return switch (element) {
            case IType type -> type.getFullyQualifiedName('.');
            case IMethod method -> typeName(method) + "#" + method.getElementName() + "(" + parameters(method) + ")";
            case IField field -> typeName(field) + "#" + field.getElementName();
            case IInitializer initializer -> typeName(initializer) + "#{initializer}";
            case ILocalVariable local -> qualifiedName(local.getParent()) + " " + local.getElementName();
            case ITypeParameter parameter -> qualifiedName(parameter.getParent())
                                             + " <"
                                             + parameter.getElementName()
                                             + ">";
            default -> element.getElementName();
        };
    }

    /// The kind of element: class, interface, enum, record, annotation, method, constructor, field,
    /// enum constant, parameter, local variable, and others.
    public static String kind(IJavaElement element) {
        try {
            return switch (element) {
                case IType type when type.isAnnotation() -> "annotation";
                case IType type when type.isInterface() -> "interface";
                case IType type when type.isEnum() -> "enum";
                case IType type when type.isRecord() -> "record";
                case IType _ -> "class";
                case IMethod method when method.isConstructor() -> "constructor";
                case IMethod _ -> "method";
                case IField field when field.isEnumConstant() -> "enum constant";
                case IField field when field.isRecordComponent() -> "record component";
                case IField _ -> "field";
                case IInitializer _ -> "initializer";
                case ILocalVariable local when local.isParameter() -> "parameter";
                case ILocalVariable _ -> "local variable";
                case ITypeParameter _ -> "type parameter";
                default -> switch (element.getElementType()) {
                    case IJavaElement.PACKAGE_FRAGMENT -> "package";
                    case IJavaElement.IMPORT_DECLARATION -> "import";
                    case IJavaElement.COMPILATION_UNIT -> "file";
                    default -> "element";
                };
            };
        }
        catch (JavaModelException _) {
            return "element";
        }
    }

    /// A short signature: `bar(String, int) : boolean` for a method, `count : int` for a field, the
    /// simple name for a type.
    public static String signature(IJavaElement element) {
        try {
            return switch (element) {
                case IMethod method when method.isConstructor() -> method.getElementName()
                                                                   + "("
                                                                   + parameters(method)
                                                                   + ")";
                case IMethod method -> method.getElementName()
                                       + "("
                                       + parameters(method)
                                       + ") : "
                                       + Signature.toString(method.getReturnType());
                case IField field -> field.getElementName() + " : " + Signature.toString(field.getTypeSignature());
                case ILocalVariable local -> local.getElementName()
                                             + " : "
                                             + Signature.toString(local.getTypeSignature());
                default -> element.getElementName();
            };
        }
        catch (JavaModelException | IllegalArgumentException _) {
            return element.getElementName();
        }
    }

    /// The parameter types of a method as simple names without type arguments, such as
    /// `String, List`.
    public static String parameters(IMethod method) {
        List<String> names = new ArrayList<>();
        for (String type : method.getParameterTypes()) {
            names.add(simpleType(type));
        }

        return String.join(", ", names);
    }

    /// A type signature as a simple name without type arguments, such as `List[]` for
    /// `QList<QString;>;[]`. A nested type gives its own name: `Entry` for `Ljava.util.Map$Entry;`.
    public static String simpleType(String signature) {
        String erased = Signature.getTypeErasure(signature);
        String name = Signature.toString(erased);
        String base = name;
        String suffix = "";

        int arrays = name.indexOf('[');
        if (arrays >= 0) {
            base = name.substring(0, arrays);
            suffix = name.substring(arrays);
        }

        int dot = Math.max(base.lastIndexOf('.'), base.lastIndexOf('$'));

        return base.substring(dot + 1) + suffix;
    }

    /// The member the element belongs to: the element itself for a member, the declaring member of
    /// a local variable, the method around a lambda. Absent outside every member.
    public static @Nullable IMember enclosingMember(IJavaElement element) {
        IJavaElement current = element;
        while (current != null) {
            switch (current) {
                case IMethod method when method.isLambdaMethod() -> {
                    current = current.getParent();
                }
                case IMember member -> {
                    return member;
                }
                default -> {
                    current = current.getParent();
                }
            }
        }
        return null;
    }

    private static boolean isBinary(IJavaElement element) {
        return element.getAncestor(IJavaElement.CLASS_FILE) != null;
    }

    private static int nameOffset(ISourceReference reference) throws JavaModelException {
        ISourceRange name = reference.getNameRange();
        if (name != null && name.getOffset() >= 0) {
            return name.getOffset();
        }

        ISourceRange range = reference.getSourceRange();
        if (range != null) {
            return range.getOffset();
        }

        return -1;
    }

    private static Where where(IJavaElement element, //
                               PathContext paths) {
        IResource resource = element.getResource();
        if (resource != null && isBinary(element) == false) {
            return new Where(paths.locate(resource), null, true);
        }

        IPath path = element.getPath();
        if (path == null) {
            return Where.UNKNOWN;
        }

        String entry = entry(element);
        IResource archive = ResourcesPlugin.getWorkspace() //
                                           .getRoot() //
                                           .findMember(path);
        if (archive != null) {
            return new Where(paths.locate(archive), entry, true);
        }

        PathMapper.Output output = paths.outputHost(path.toOSString());

        return new Where(Location.of(output.path()), entry, output.clientForm());
    }

    /// The class file of a binary element inside its archive, such as `java/util/List.class`.
    private static @Nullable String entry(IJavaElement element) {
        IJavaElement classFile = element.getAncestor(IJavaElement.CLASS_FILE);
        if (classFile == null) {
            return null;
        }

        IJavaElement fragment = classFile.getParent();
        if (fragment == null || fragment.getElementName().isEmpty()) {
            return classFile.getElementName();
        }

        return fragment.getElementName() //
                       .replace('.', '/')
               + "/"
               + classFile.getElementName();
    }

    private static String typeName(IMember member) {
        IType type = member.getDeclaringType();
        if (type == null) {
            return "";
        }

        return type.getFullyQualifiedName('.');
    }

    private JavaElements() {
        // Static functions only
    }
}
