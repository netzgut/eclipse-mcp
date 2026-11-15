package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.TypeNameMatch;
import org.eclipse.jdt.core.search.TypeNameMatchRequestor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;

/// Finds the Java element a [SymbolAddress] names.
///
/// Every failure is a [ToolFailure] that says what to pass instead, such as the column of the wanted
/// occurrence or the parameter types of the wanted overload.
@NullMarked
public final class SymbolResolver {

    private static final int LISTED_CANDIDATES = 10;

    /// The element the address names.
    public static IJavaElement resolve(SymbolAddress address,
                                       PathContext paths,
                                       SourceLines lines,
                                       IProgressMonitor monitor) throws ToolFailure, CoreException {
        return switch (address) {
            case SymbolAddress.AtLine atLine -> atLine(atLine, paths, lines);
            case SymbolAddress.Qualified qualified -> qualified(qualified, monitor);
        };
    }

    /// The compilation unit of a Java file on a project's build path.
    public static ICompilationUnit compilationUnit(String path, //
                                                   PathContext paths) throws ToolFailure {
        IResource resource = paths.resource(path);
        if (resource instanceof IFile file && JavaCore.create(file) instanceof ICompilationUnit unit && unit.exists()) {
            return unit;
        }

        throw new ToolFailure(path + " is not a Java source file on the build path of an open Java project.");
    }

    private static IJavaElement atLine(SymbolAddress.AtLine address,
                                       PathContext paths,
                                       SourceLines lines) throws ToolFailure, CoreException {
        ICompilationUnit unit = compilationUnit(address.path(), paths);
        String text = lines.text(unit, address.line());
        if (text == null) {
            throw new ToolFailure("%s has %d lines, so there is no line %d.".formatted(address.path(),
                                                                                       lines.count(unit),
                                                                                       address.line()));
        }

        List<Integer> columns = SymbolAddress.occurrences(text, address.name());
        if (columns.isEmpty()) {
            throw new ToolFailure("\"%s\" does not occur on line %d of %s. The line reads: %s".formatted(address.name(),
                                                                                                         address.line(),
                                                                                                         address.path(),
                                                                                                         text.strip()));
        }

        int lineStart = lines.start(unit, address.line());
        if (address.column() != null) {
            int column = column(address, columns);
            IJavaElement element = select(unit, lineStart + column - 1, address.name());
            if (element == null) {
                throw unresolved(address);
            }

            return element;
        }

        Map<IJavaElement, List<Integer>> resolved = new LinkedHashMap<>();
        for (int column : columns) {
            IJavaElement element = select(unit, lineStart + column - 1, address.name());
            if (element != null) {
                resolved.computeIfAbsent(element, _ -> new ArrayList<>()).add(column);
            }
        }

        if (resolved.isEmpty()) {
            throw unresolved(address);
        }

        if (resolved.size() > 1) {
            String listed =
                resolved.entrySet().stream()
                        .map(entry -> "%s at column %s".formatted(JavaElements.qualifiedName(entry.getKey()),
                                                                  entry.getValue().getFirst()))
                        .collect(Collectors.joining(", "));
            throw new ToolFailure("\"%s\" on line %d names %d different symbols: %s. Pass column to choose one.".formatted(address.name(),
                                                                                                                           address.line(),
                                                                                                                           resolved.size(),
                                                                                                                           listed));
        }

        return resolved.keySet() //
                       .iterator() //
                       .next();
    }

    /// The element at an offset, absent where Eclipse resolves nothing, such as in a comment
    /// or string.
    private static @Nullable IJavaElement select(ICompilationUnit unit, //
                                                 int offset,
                                                 String name) throws CoreException {
        IJavaElement[] elements = unit.codeSelect(offset, name.length());
        if (elements.length == 0) {
            return null;
        }
        return elements[0];
    }

    private static ToolFailure unresolved(SymbolAddress.AtLine address) {
        return new ToolFailure(("\"%s\" on line %d is no symbol Eclipse can resolve. It may be a keyword, part of a "
                                + "comment or string, or in code that does not compile.").formatted(address.name(),
                                                                                                    address.line()));
    }

    /// The column of the occurrence the address means.
    private static int column(SymbolAddress.AtLine address, //
                              List<Integer> columns) throws ToolFailure {
        Integer wanted = address.column();
        if (wanted == null) {
            return columns.getFirst();
        }

        for (int column : columns) {
            if (wanted >= column && wanted < column + address.name().length()) {
                return column;
            }
        }

        String listed = columns.stream() //
                               .map(String::valueOf) //
                               .collect(Collectors.joining(", "));

        throw new ToolFailure("No occurrence of \"%s\" on line %d covers column %d. It starts at columns %s.".formatted(address.name(),
                                                                                                                        address.line(),
                                                                                                                        wanted,
                                                                                                                        listed));
    }

    private static IJavaElement qualified(SymbolAddress.Qualified address, //
                                          IProgressMonitor monitor) throws ToolFailure, CoreException {
        IType type = type(address.type(), monitor);
        String member = address.member();
        if (member == null) {
            return type;
        }

        List<IType> types = new ArrayList<>();
        types.add(type);
        for (IType supertype : type.newSupertypeHierarchy(monitor).getAllSupertypes(type)) {
            types.add(supertype);
        }

        List<String> parameters = address.parameters();
        if (parameters == null) {
            for (IType candidate : types) {
                IField field = candidate.getField(member);
                if (field.exists()) {
                    return field;
                }
                if (methods(candidate, member).isEmpty() == false) {
                    break;
                }
            }
        }

        List<IMethod> named = inheritedMethods(types, member);
        String typeName = type.getFullyQualifiedName('.');
        if (named.isEmpty()) {
            throw new ToolFailure("%s and its supertypes have no method or field %s.".formatted(typeName, member));
        }

        if (parameters == null) {
            if (named.size() == 1) {
                return named.getFirst();
            }
            throw new ToolFailure("%s has %d overloads of %s. Pass the parameter types, one of: %s".formatted(typeName,
                                                                                                              named.size(),
                                                                                                              member,
                                                                                                              overloads(named)));
        }

        for (IMethod method : named) {
            if (matches(method, parameters)) {
                return method;
            }
        }

        throw new ToolFailure("%s has no %s(%s). Its overloads are: %s".formatted(typeName,
                                                                                  member,
                                                                                  String.join(", ", parameters),
                                                                                  overloads(named)));
    }

    /// The methods of the name in the types, most derived first. An overridden method is left out:
    /// the overriding one, which comes earlier, has the same parameter types.
    private static List<IMethod> inheritedMethods(List<IType> types, //
                                                  String name) throws CoreException {
        Map<List<String>, IMethod> methods = new LinkedHashMap<>();
        for (IType type : types) {
            for (IMethod method : methods(type, name)) {
                methods.putIfAbsent(parameterTypes(method), method);
            }
        }

        return new ArrayList<>(methods.values());
    }

    private static List<String> parameterTypes(IMethod method) {
        return Arrays.stream(method.getParameterTypes()) //
                     .map(JavaElements::simpleType) //
                     .toList();
    }

    /// A type by name: qualified, such as `com.x.Foo.Inner`, or starting with a simple name, such
    /// as `Foo`, `Foo.Inner` or `Map.Entry`.
    private static IType type(String name, //
                              IProgressMonitor monitor) throws ToolFailure, CoreException {
        if (name.contains(".") == false) {
            return bySimpleName(name, monitor);
        }

        IType found = null;
        for (IJavaProject project : JavaElements.javaProjects()) {
            IType type = project.findType(name, monitor);
            if (type != null && type.exists() && (found == null || found.isBinary() && type.isBinary() == false)) {
                found = type;
            }
        }

        if (found != null) {
            return found;
        }

        IType nested = nested(name, monitor);
        if (nested == null) {
            throw new ToolFailure(("No type %s in the open Java projects or their libraries. "
                                   + "find_types searches by name pattern.").formatted(name));
        }

        return nested;
    }

    /// The first segment as a simple type name, then member types down the other segments. Absent
    /// when no type has that name or no such member type.
    private static @Nullable IType nested(String name, //
                                          IProgressMonitor monitor) throws ToolFailure, CoreException {
        String[] segments = name.split("\\.");
        Map<String, IType> outer = typesNamed(segments[0], monitor);
        Map<String, IType> found = new LinkedHashMap<>();
        for (IType type : outer.values()) {
            IType current = type;
            for (int idx = 1; idx < segments.length && current != null; idx++) {
                IType member = current.getType(segments[idx]);
                current = member.exists() ? member : null;
            }

            if (current != null) {
                found.merge(current.getFullyQualifiedName('.'), //
                            current,
                            SymbolResolver::preferSource);
            }
        }

        if (found.isEmpty()) {
            return null;
        }

        return choose(found, name);
    }

    private static IType bySimpleName(String name, //
                                      IProgressMonitor monitor) throws ToolFailure, CoreException {
        Map<String, IType> found = typesNamed(name, monitor);
        if (found.isEmpty()) {
            throw new ToolFailure("No type named %s in the open Java projects or their libraries.".formatted(name));
        }

        return choose(found, name);
    }

    /// The one type, or the one source type among them. Several are an error that lists them.
    private static IType choose(Map<String, IType> found, String name) throws ToolFailure {
        if (found.size() == 1) {
            return found.values().iterator().next();
        }

        List<IType> sources = found.values() //
                                   .stream() //
                                   .filter(type -> type.isBinary() == false) //
                                   .toList();
        if (sources.size() == 1) {
            return sources.getFirst();
        }

        String listed = found.keySet() //
                             .stream() //
                             .limit(LISTED_CANDIDATES) //
                             .collect(Collectors.joining(", "));
        throw new ToolFailure("%d types are named %s. Pass the qualified name, such as one of: %s".formatted(found.size(),
                                                                                                             name,
                                                                                                             listed));
    }

    /// The types with this simple name, by qualified name, a source type before a binary one of the
    /// same name.
    private static Map<String, IType> typesNamed(String name, //
                                                 IProgressMonitor monitor) throws CoreException {
        Map<String, IType> found = new LinkedHashMap<>();
        IJavaSearchScope scope =
            SearchEngine.createJavaSearchScope(JavaElements.javaProjects(),
                                               IJavaSearchScope.SOURCES
                                                                            | IJavaSearchScope.APPLICATION_LIBRARIES
                                                                            | IJavaSearchScope.SYSTEM_LIBRARIES);
        TypeNameMatchRequestor requestor = new TypeNameMatchRequestor() {

            @Override
            public void acceptTypeNameMatch(@Nullable TypeNameMatch match) {
                if (match != null) {
                    IType type = match.getType();
                    found.merge(type.getFullyQualifiedName('.'), //
                                type,
                                SymbolResolver::preferSource);
                }
            }
        };

        new SearchEngine().searchAllTypeNames(null,
                                              SearchPattern.R_EXACT_MATCH,
                                              name.toCharArray(),
                                              SearchPattern.R_EXACT_MATCH | SearchPattern.R_CASE_SENSITIVE,
                                              IJavaSearchConstants.TYPE,
                                              scope,
                                              requestor,
                                              IJavaSearchConstants.WAIT_UNTIL_READY_TO_SEARCH,
                                              monitor);

        return found;
    }

    private static IType preferSource(IType first, //
                                      IType second) {
        if (first.isBinary() && second.isBinary() == false) {
            return second;
        }

        return first;
    }

    private static List<IMethod> methods(IType type, //
                                         String name) throws CoreException {
        List<IMethod> methods = new ArrayList<>();
        for (IMethod method : type.getMethods()) {
            if (method.getElementName().equals(name)) {
                methods.add(method);
            }
        }

        return methods;
    }

    private static boolean matches(IMethod method, //
                                   List<String> parameters) {
        String[] types = method.getParameterTypes();
        if (types.length != parameters.size()) {
            return false;
        }

        for (int idx = 0; idx < types.length; idx++) {
            if (JavaElements.simpleType(types[idx]).equals(SymbolAddress.simpleType(parameters.get(idx))) == false) {
                return false;
            }
        }

        return true;
    }

    private static String overloads(List<IMethod> methods) {
        return methods.stream() //
                      .map(JavaElements::qualifiedName) //
                      .collect(Collectors.joining(", "));
    }

    private SymbolResolver() {
        // Static functions only
    }
}
