package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.ClassInstanceCreation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ConstructorInvocation;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.SuperConstructorInvocation;
import org.eclipse.jdt.core.dom.SuperMethodInvocation;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchMatch;
import org.eclipse.jdt.core.search.SearchParticipant;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.SearchRequestor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `get_call_hierarchy`: the callers of a method, or the methods it calls, to a depth.
///
/// Callers come from a reference search in the workspace sources. Callees come from the method's syntax tree, so a
/// library method has no callees.
@NullMarked
public final class GetCallHierarchyTool extends JdtTool {

    static final int DEFAULT_DEPTH = 1;
    static final int MAX_DEPTH     = 5;

    /// The tree stops growing at this many entries; the result says so.
    static final int MAX_ENTRIES = 500;

    /// One entry of the tree.
    ///
    /// @param callLines where the calls are: in this entry's file for callers, in the parent's file for callees
    /// @param repeated the member is expanded elsewhere in the tree and not here
    /// @param implicit the member has no declaration in source, such as a default constructor; its location is
    ///            its type's
    record Entry(int depth,
                 JavaElements.Located member, //
                 List<Integer> callLines,
                 boolean repeated,
                 boolean implicit) {
    }

    /// A node of the tree while it is built.
    private static final class Node {

        private final IMember         member;
        private final @Nullable Entry entry;
        private final List<Node>      children = new ArrayList<>();

        Node(IMember member, @Nullable Entry entry) {
            this.member = member;
            this.entry = entry;
        }
    }

    /// The state of one call: the tree, the members that are or will be expanded, parsed syntax trees.
    private static final class Walk {

        private final JdtCall                                call;
        private final int                                    maxDepth;
        private final boolean                                callers;
        private final Node                                   root;
        private final Deque<Node>                            queue   = new ArrayDeque<>();
        private final Set<IMember>                           claimed = new HashSet<>();
        private final Map<ICompilationUnit, CompilationUnit> trees   = new HashMap<>();
        private int                                          size;
        private boolean                                      full;

        Walk(JdtCall call, int maxDepth, boolean callers, IMethod method) {
            this.call = call;
            this.maxDepth = maxDepth;
            this.callers = callers;
            this.root = new Node(method, null);
            this.claimed.add(method);
            this.queue.add(this.root);
        }

        /// The entries depth first, as the tree reads.
        List<Entry> entries() {
            List<Entry> entries = new ArrayList<>();
            flatten(this.root, entries);
            return entries;
        }

        private static void flatten(Node node, List<Entry> entries) {
            for (Node child : node.children) {
                if (child.entry != null) {
                    entries.add(child.entry);
                }
                flatten(child, entries);
            }
        }
    }

    private static final String NAME  = "get_call_hierarchy";
    private static final String TITLE = "Get Call Hierarchy";

    private static final String DESCRIPTION =
        "Shows who calls a method or constructor (callers), or what it calls (callees), as a tree to a depth "
                                              + "of up to "
                                              + MAX_DEPTH
                                              + ". Callers are searched in the workspace sources. Each entry has the "
                                              + "lines of the calls. The tree is built level by level. A member is expanded once, where it is "
                                              + "nearest the root; elsewhere it is marked repeated. A member without source declaration, such as a "
                                              + "default constructor, is marked implicit.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {%s,
           "direction": {"type": "string", "enum": ["callers", "callees"], "description": "Default callers"},
           "depth": {"type": "integer", "minimum": 1, "maximum": %d, "description": "Levels to expand; default %d"},
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800, "description": "Stop after this long and return what was found; default 120"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "additionalProperties": false}
        """.formatted(SymbolAddress.SCHEMA_PROPERTIES,
                      MAX_DEPTH,
                      DEFAULT_DEPTH);

    private static final JsonObject OUTPUT_SCHEMA = outputSchema();

    public GetCallHierarchyTool(Environment environment) {
        super(environment, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    private static JsonObject outputSchema() {
        JsonObject schema = ListResult.outputSchema("calls",
                                                    """
                                                    {"type": "object", "properties": {
                                                       "depth": {"type": "integer", "description": "1 for direct callers or callees"},
                                                       "member": %s,
                                                       "callLines": {"type": "array", "items": {"type": "integer"},
                                                                     "description": "Lines of the calls: in this member's file for callers, in the parent's file for callees"},
                                                       "repeated": {"type": "boolean", "description": "Expanded elsewhere in the tree"},
                                                       "implicit": {"type": "boolean", "description": "No declaration in source; the location is its type's"}},
                                                     "required": ["depth", "member", "callLines"]}"""
                                                                                     .formatted(JavaElements.SCHEMA));
        JsonObject properties = schema.getAsJsonObject("properties");
        properties.add("method", JsonParser.parseString(JavaElements.SCHEMA));
        properties.add("direction", JsonParser.parseString("{\"type\": \"string\"}"));
        schema.getAsJsonArray("required").add("method");
        return schema;
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        IJavaElement element = call.symbol();
        if (element instanceof IMethod == false) {
            throw new ToolFailure("%s is a %s. The call hierarchy needs a method or constructor.".formatted(JavaElements.qualifiedName(element),
                                                                                                            JavaElements.kind(element)));
        }

        IMethod method = (IMethod) element;
        boolean callers = "callees".equals(call.arguments().optionalString("direction")) == false;
        Walk walk = new Walk(call, call.arguments().integer("depth", DEFAULT_DEPTH), callers, method);
        call.collect(() -> expand(walk));
        if (walk.full) {
            call.note("Stopped after %d entries. Lower the depth.".formatted(MAX_ENTRIES));
        }

        List<Entry> entries = walk.entries();

        JavaElements.Located root = call.locate(method);
        String direction = "callers";
        String verb = "calls at";
        if (callers == false) {
            direction = "callees";
            verb = "called at";
        }

        String summary =
            "%s of %s %s: %d entries.".formatted(direction, root.qualifiedName(), root.location(), entries.size());
        String callVerb = verb;

        Page<Entry> page = Page.of(entries, call.arguments(), Page.DEFAULT_LIMIT);

        return call.list(ListResult.of(page, "calls") //
                                   .summary(summary) //
                                   .extra("method", root.json()) //
                                   .extra("direction", new JsonPrimitive(direction)) //
                                   .line(entry -> line(entry, callVerb)) //
                                   .json(GetCallHierarchyTool::json));
    }

    /// Expands the queued nodes level by level, until the depth, the cap or the deadline is reached.
    private static void expand(Walk walk) throws CoreException {
        while (walk.queue.isEmpty() == false && walk.full == false) {
            Node node = walk.queue.removeFirst();
            int depth = node.entry == null ? 1 : node.entry.depth() + 1;
            Map<? extends IMember, List<Integer>> found = Map.of();
            if (walk.callers) {
                found = callers(node.member, walk);
            }
            else if (node.member instanceof IMethod method) {
                found = callees(method, walk);
            }

            for (var entry : found.entrySet()) {
                add(node, //
                    entry.getKey(),
                    depth,
                    entry.getValue(),
                    walk);
            }
        }
    }

    private static Map<IMember, List<Integer>> callers(IMember target, //
                                                       Walk walk) throws CoreException {
        Map<IMember, List<Integer>> found = new LinkedHashMap<>();
        SearchPattern pattern = SearchPattern.createPattern(target, IJavaSearchConstants.REFERENCES);
        if (pattern == null) {
            return found;
        }

        IJavaSearchScope scope =
            SearchEngine.createJavaSearchScope(JavaElements.javaProjects(), IJavaSearchScope.SOURCES);
        List<SearchMatch> matches = new ArrayList<>();

        new SearchEngine().search(pattern,
                                  new SearchParticipant[] { SearchEngine.getDefaultSearchParticipant() },
                                  scope,
                                  new SearchRequestor() {

                                      @Override
                                      public void acceptSearchMatch(@Nullable SearchMatch match) {
                                          if (match != null) {
                                              matches.add(match);
                                          }
                                      }
                                  },
                                  walk.call.monitor());

        for (SearchMatch match : matches) {
            if (match.getElement() instanceof IJavaElement container) {
                IMember caller = JavaElements.enclosingMember(container);
                ITypeRoot root = JavaElements.typeRoot(container);
                if (caller != null && root != null) {
                    found.computeIfAbsent(caller, _ -> new ArrayList<>())
                         .add(walk.call.lines().line(root, match.getOffset()));
                }
            }
        }

        return found;
    }

    private static Map<IMethod, List<Integer>> callees(IMethod caller, //
                                                       Walk walk) throws CoreException {
        ICompilationUnit unit = caller.getCompilationUnit();
        if (unit == null || caller.exists() == false) {
            return Map.of();
        }

        CompilationUnit tree = walk.trees.get(unit);
        if (tree == null) {
            ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
            parser.setSource(unit);
            parser.setResolveBindings(true);
            tree = (CompilationUnit) parser.createAST(walk.call.monitor());
            walk.trees.put(unit, tree);
        }

        return calls(tree, caller);
    }

    /// The methods called in `caller`'s body, with the lines of the calls, in order of first call.
    private static Map<IMethod, List<Integer>> calls(CompilationUnit tree, //
                                                     IMethod caller) {
        Map<IMethod, List<Integer>> found = new LinkedHashMap<>();

        tree.accept(new ASTVisitor() {

            @Override
            public boolean visit(@Nullable MethodDeclaration declaration) {
                if (declaration == null) {
                    return false;
                }

                IMethodBinding binding = declaration.resolveBinding();
                if (binding != null && caller.equals(binding.getJavaElement())) {
                    declaration.accept(new CallCollector(tree, found));
                    return false;
                }

                return true;
            }
        });

        return found;
    }

    /// Collects the method and constructor calls below a node.
    private static final class CallCollector extends ASTVisitor {

        private final CompilationUnit             tree;
        private final Map<IMethod, List<Integer>> found;

        CallCollector(CompilationUnit tree, //
                      Map<IMethod, List<Integer>> found) {
            this.tree = tree;
            this.found = found;
        }

        @Override
        public boolean visit(@Nullable MethodInvocation node) {
            if (node != null) {
                record(node, node.resolveMethodBinding());
            }

            return true;
        }

        @Override
        public boolean visit(@Nullable SuperMethodInvocation node) {
            if (node != null) {
                record(node, node.resolveMethodBinding());
            }

            return true;
        }

        @Override
        public boolean visit(@Nullable ClassInstanceCreation node) {
            if (node != null) {
                record(node, node.resolveConstructorBinding());
            }

            return true;
        }

        @Override
        public boolean visit(@Nullable ConstructorInvocation node) {
            if (node != null) {
                record(node, node.resolveConstructorBinding());
            }

            return true;
        }

        @Override
        public boolean visit(@Nullable SuperConstructorInvocation node) {
            if (node != null) {
                record(node, node.resolveConstructorBinding());
            }

            return true;
        }

        private void record(ASTNode node, //
                            @Nullable IMethodBinding binding) {
            if (binding == null) {
                return;
            }

            IMethod method = method(binding.getMethodDeclaration());
            if (method != null) {
                this.found.computeIfAbsent(method, _ -> new ArrayList<>())
                          .add(this.tree.getLineNumber(node.getStartPosition()));
            }
        }

        /// The method of a binding. JDT has no element for an implicit method, such as `values()` of an enum or a
        /// record's accessor; it gets a handle on its type, which does not exist.
        private static @Nullable IMethod method(IMethodBinding binding) {
            if (binding.getJavaElement() instanceof IMethod method) {
                return method;
            }

            ITypeBinding declaring = binding.getDeclaringClass();
            if (declaring != null && declaring.getJavaElement() instanceof IType type) {
                return implicitMethod(binding, type);
            }

            return null;
        }

        private static IMethod implicitMethod(IMethodBinding binding, //
                                              IType type) {
            String[] parameters =
                Arrays.stream(binding.getParameterTypes())
                      .map(parameter -> Signature.createTypeSignature(parameter.getErasure().getQualifiedName(), true))
                      .toArray(String[]::new);
            String name = binding.isConstructor() ? type.getElementName() : binding.getName();
            return type.getMethod(name, parameters);
        }
    }

    /// Adds an entry below `parent`, and queues it for expansion unless it is too deep, implicit, or already expanded
    /// or queued elsewhere. An entry that cannot be described becomes a note.
    private static void add(Node parent,
                            IMember member,
                            int depth,
                            List<Integer> lines,
                            Walk walk) throws CoreException {
        if (walk.call.monitor().isCanceled()) {
            throw new OperationCanceledException();
        }

        if (walk.size >= MAX_ENTRIES) {
            walk.full = true;
            return;
        }

        List<Integer> distinct = lines.stream().distinct().sorted().toList();
        boolean implicit = member.exists() == false;
        JavaElements.Located located;

        try {
            located = implicit ? implicitMember(member, walk.call) : walk.call.locate(member);
        }
        catch (CoreException e) {
            walk.call.note("Left out %s: %s".formatted(JavaElements.qualifiedName(member), e.getMessage()));
            return;
        }

        boolean expandable = implicit == false && depth < walk.maxDepth;
        boolean repeated = expandable && walk.claimed.add(member) == false;
        Node node = new Node(member, new Entry(depth, located, distinct, repeated, implicit));
        parent.children.add(node);
        walk.size++;
        if (expandable && repeated == false) {
            walk.queue.addLast(node);
        }
    }

    /// A member without source declaration, located at its declaring type.
    private static JavaElements.Located implicitMember(IMember member, //
                                                       JdtCall call) throws CoreException {
        IType type = member.getDeclaringType();
        if (type == null) {
            throw new CoreException(Status.error("It has no declaring type."));
        }

        JavaElements.Located at = call.locate(type);
        String kind =
            member instanceof IMethod method && method.getElementName().equals(type.getElementName()) ? "constructor"
                                                                                                      : "method";
        return new JavaElements.Located(kind,
                                        JavaElements.qualifiedName(member),
                                        JavaElements.signature(member),
                                        at.where(),
                                        at.line(),
                                        0,
                                        at.binary(),
                                        null,
                                        null);
    }

    private static String line(Entry entry, //
                               String verb) {
        String calls = entry.callLines().stream() //
                            .map(String::valueOf) //
                            .collect(Collectors.joining(", "));

        String text = "%s%s %s, %s %s".formatted("  ".repeat(entry.depth()),
                                                 entry.member().qualifiedName(),
                                                 entry.member().location(),
                                                 verb,
                                                 calls);
        if (entry.repeated()) {
            text = text + " (repeated)";
        }

        if (entry.implicit()) {
            text = text + " (implicit)";
        }

        return text;
    }

    private static JsonObject json(Entry entry) {
        JsonObject json = new JsonObject();
        json.addProperty("depth", entry.depth());
        json.add("member", entry.member().json());

        JsonArray lines = new JsonArray();
        entry.callLines().forEach(lines::add);
        json.add("callLines", lines);

        if (entry.repeated()) {
            json.addProperty("repeated", true);
        }

        if (entry.implicit()) {
            json.addProperty("implicit", true);
        }

        return json;
    }
}
