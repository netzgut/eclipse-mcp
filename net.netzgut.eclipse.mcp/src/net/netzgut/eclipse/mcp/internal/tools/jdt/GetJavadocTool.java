package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageDeclaration;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.ISourceRange;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Javadoc;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `get_javadoc`: the documentation comment of a symbol, from its source.
///
/// Library symbols have one only when their source is attached. Javadoc from a web location is not fetched.
@NullMarked
public final class GetJavadocTool extends JdtTool {

    private static final String  INHERIT_DOC = "{@inheritDoc}";
    private static final Pattern BLOCK_TAG   = Pattern.compile("(?m)^@\\w+");
    private static final String  NAME        = "get_javadoc";
    private static final String  TITLE       = "Get Javadoc";

    private static final String DESCRIPTION =
        "Returns the Javadoc of a Java type, method, field or package as written in its source, without the "
                                              + "comment markers. Works for /** */ and /// comments. A method without one inherits it from the "
                                              + "method it overrides, and {@inheritDoc} is filled in; from then names that method. A record "
                                              + "component reads the record's @param. Library symbols need attached source. For the code itself, use get_source.";

    private static final String INPUT_SCHEMA = """
                                               {"type": "object", "properties": {%s},
                                                "additionalProperties": false}
                                               """.formatted(SymbolAddress.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  "symbol": %s,
                                  "javadoc": {"type": "string", "description": "Absent when the symbol has none"},
                                  "from": {"type": "string", "description": "The symbol the text was inherited from"},
                                  "notes": {"type": "array", "items": {"type": "string"}},
                                  "unsavedFiles": {"type": "array", "items": {"type": "string"}}},
                                "required": ["symbol"]}
                               """.formatted(JavaElements.SCHEMA)).getAsJsonObject();

    public GetJavadocTool(Environment environment) {
        super(environment, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    /// A comment found for an element.
    ///
    /// @param from the element whose source holds the comment, when it is another one: an overridden method, or the
    ///            record of a component
    private record Found(String text, //
                         @Nullable IJavaElement from) {
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        IJavaElement element = call.symbol();
        JavaElements.Located located = call.locate(element);

        JsonObject json = new JsonObject();
        json.add("symbol", located.json());

        String header = "%s %s %s".formatted(located.kind(), located.qualifiedName(), located.location());

        ITypeRoot root = JavaElements.typeRoot(element);
        if (located.binary() && root != null && root.getSource() == null) {
            return call.single(header
                               + "\n"
                               + located.qualifiedName()
                               + " is in a library without attached source, so its Javadoc is unknown.",
                               json);
        }

        Found found = find(element, call);
        if (found == null) {
            return call.single(header + "\n" + located.qualifiedName() + " has no Javadoc.", json);
        }

        json.addProperty("javadoc", found.text());

        String text = header + "\n" + found.text();
        IJavaElement source = found.from();
        if (source != null) {
            String from = JavaElements.qualifiedName(source);
            json.addProperty("from", from);
            text = header + "\n(from " + from + ")\n" + found.text();
        }

        return call.single(text, json);
    }

    /// The element's own comment with `{@inheritDoc}` resolved, else an inherited one. Absent when there is none.
    private static @Nullable Found find(IJavaElement element, //
                                        JdtCall call) throws CoreException {
        if (element instanceof IPackageDeclaration
            && element.getAncestor(IJavaElement.PACKAGE_FRAGMENT) instanceof IPackageFragment fragment) {
            return find(fragment, call);
        }

        if (element instanceof IPackageFragment fragment) {
            String text = packageComment(fragment);
            return text == null ? null : new Found(text, null);
        }

        if (element instanceof IField field && field.isRecordComponent() && field.getDeclaringType() != null) {
            String own = raw(field);
            if (own != null) {
                return new Found(strip(own), null);
            }

            IType record = field.getDeclaringType();
            String recordComment = raw(record);
            String param = recordComment == null ? null : param(strip(recordComment), field.getElementName());

            return param == null ? null : new Found(param, record);
        }

        String own = raw(element);
        if (element instanceof IMethod method && method.isConstructor() == false) {
            List<IMethod> overridden = overridden(method, call);
            if (own == null) {
                for (IMethod parent : overridden) {
                    String inherited = raw(parent);
                    if (inherited == null) {
                        continue;
                    }
                    return new Found(resolveInheritDoc(strip(inherited), overridden, parent), parent);
                }

                return null;
            }

            return new Found(resolveInheritDoc(strip(own), overridden, null), null);
        }

        if (own == null) {
            return null;
        }

        return new Found(strip(own), null);
    }

    /// Replaces `{@inheritDoc}` with the main description of the nearest overridden method with a comment,
    /// after `skip`.
    private static String resolveInheritDoc(String text,
                                            List<IMethod> overridden,
                                            @Nullable IMethod skip) throws CoreException {
        if (text.contains(INHERIT_DOC) == false) {
            return text;
        }

        boolean after = skip == null;
        for (IMethod parent : overridden) {
            if (after == false) {
                after = parent.equals(skip);
                continue;
            }

            String inherited = raw(parent);
            if (inherited != null) {
                String parentText = resolveInheritDoc(strip(inherited), overridden, parent);
                return text.replace(INHERIT_DOC, mainDescription(parentText));
            }
        }

        return text.replace(INHERIT_DOC, "");
    }

    /// The methods the method overrides or implements, nearest first: same name and parameter types.
    private static List<IMethod> overridden(IMethod method, //
                                            JdtCall call) throws CoreException {
        IType type = method.getDeclaringType();
        List<IMethod> found = new ArrayList<>();
        if (type == null) {
            return found;
        }

        ITypeHierarchy hierarchy = type.newSupertypeHierarchy(call.monitor());
        for (IType supertype : hierarchy.getAllSupertypes(type)) {
            for (IMethod candidate : supertype.getMethods()) {
                if (candidate.getElementName().equals(method.getElementName())
                    && parameters(candidate).equals(parameters(method))) {
                    found.add(candidate);
                }
            }
        }

        return found;
    }

    private static List<String> parameters(IMethod method) {
        return Arrays.stream(method.getParameterTypes()) //
                     .map(JavaElements::simpleType) //
                     .toList();
    }

    /// The text before the first block tag, such as `@param`.
    static String mainDescription(String text) {
        Matcher tag = BLOCK_TAG.matcher(text);
        return tag.find() ? text.substring(0, tag.start()).strip() : text.strip();
    }

    /// The text of `@param name`, absent when the comment has none.
    static @Nullable String param(String text, //
                                  String name) {
        Matcher tag = Pattern.compile("(?m)^@param\\s+" + Pattern.quote(name) + "\\s+").matcher(text);
        if (tag.find() == false) {
            return null;
        }

        String rest = text.substring(tag.end());
        Matcher next = BLOCK_TAG.matcher(rest);
        return (next.find() ? rest.substring(0, next.start()) : rest).strip();
    }

    /// The comment of `package-info.java`, absent without one.
    private static @Nullable String packageComment(IPackageFragment fragment) {
        ICompilationUnit info = fragment.getCompilationUnit("package-info.java");
        if (info.exists() == false) {
            return null;
        }

        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setSource(info);
        if (parser.createAST(null) instanceof CompilationUnit tree
            && tree.getPackage() != null
            && tree.getPackage().getJavadoc() != null) {
            Javadoc comment = tree.getPackage().getJavadoc();
            try {
                String source = info.getSource();
                if (source != null) {
                    return strip(source.substring(comment.getStartPosition(),
                                                  comment.getStartPosition() + comment.getLength()));
                }
            }
            catch (JavaModelException _) {
                return null;
            }
        }
        return null;
    }

    private static @Nullable String raw(IJavaElement element) throws CoreException {
        ITypeRoot root = JavaElements.typeRoot(element);
        if (element instanceof IMember member && root != null) {
            ISourceRange range = member.getJavadocRange();
            String source = root.getSource();
            if (range != null
                && range.getOffset() >= 0
                && source != null
                && range.getOffset() + range.getLength() <= source.length()) {
                return source.substring(range.getOffset(), range.getOffset() + range.getLength());
            }
        }

        return null;
    }

    /// The comment text without `/**`, `*/`, leading `*` or `///`, and without the common indentation.
    static String strip(String comment) {
        String body = comment.strip();
        boolean markdown = body.startsWith("///");
        if (markdown == false) {
            if (body.startsWith("/**")) {
                body = body.substring(3);
            }

            if (body.endsWith("*/")) {
                body = body.substring(0, body.length() - 2);
            }
        }

        List<String> lines = new ArrayList<>();
        for (String line : body.split("\\R", -1)) {
            String text = line.stripLeading();
            if (markdown && text.startsWith("///")) {
                text = text.substring(3);
            }
            else if (markdown == false && text.startsWith("*")) {
                text = text.substring(1);
            }

            if (text.startsWith(" ")) {
                text = text.substring(1);
            }

            lines.add(text.stripTrailing());
        }

        return String.join("\n", lines).strip();
    }
}
