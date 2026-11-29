package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.ISourceRange;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.SourceRange;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.debug.core.IJavaBreakpoint;
import org.eclipse.jdt.debug.core.IJavaLineBreakpoint;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.Freshness;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.AgentBreakpoints;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.LineLocator;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.SourceLines;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.SymbolResolver;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.Json;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `set_breakpoint`: an agent breakpoint on a line, at a method's entry, or on an exception.
@NullMarked
public final class SetBreakpointTool extends BaseTool {

    private static final String NAME  = "set_breakpoint";
    private static final String TITLE = "Set Breakpoint";

    private static final String DESCRIPTION =
        "Sets a breakpoint and returns its id, such as B1. Name a line with path and line, a method's entry with "
                                              + "symbol (com.x.Foo#bar(String)), or an exception type with exception. A line without code moves to the "
                                              + "next line with code in the same method; the result names it. condition is a Java expression: the "
                                              + "breakpoint stops only where it is true. hitCount stops at the nth hit only. suspendPolicy vm stops every "
                                              + "thread instead of the hitting one. It applies to launches the agent may debug only. With launches, it "
                                              + "applies to those running debug launches only, whatever their breakpoints list says. Without launches, it "
                                              + "applies to every launch started without a breakpoints list, running or later. log makes a line or method "
                                              + "breakpoint a logpoint: it does not stop, and each hit records the value of the log expression, which "
                                              + "read_logpoints returns.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string", "description": "Java file of a line breakpoint; absolute client path or /project/... path"},
           "line": {"type": "integer", "minimum": 1, "description": "1-based line of a line breakpoint"},
           "symbol": {"type": "string", "description": "Method or constructor for a breakpoint at its entry, such as com.x.Foo#bar(String)"},
           "exception": {"type": "string", "description": "Exception type, such as java.lang.IllegalStateException"},
           "caught": {"type": "boolean", "description": "Exception breakpoint: stop where it is thrown and caught; default true"},
           "uncaught": {"type": "boolean", "description": "Exception breakpoint: stop where it is thrown and not caught; default true"},
           "condition": {"type": "string", "description": "Java expression; stop only where it is true. Not for an exception breakpoint"},
           "hitCount": {"type": "integer", "minimum": 1, "description": "Stop at the nth hit only"},
           "suspendPolicy": {"type": "string", "enum": ["thread", "vm"], "description": "Default thread"},
           "log": {"type": "string", "description": "Java expression evaluated at each hit instead of stopping, such as \\"total=\\" + total. Not for an exception breakpoint"},
           "launches": {"type": "array", "items": {"type": "string"},
                        "description": "The only running debug launches it applies to, such as L4"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  "id": {"type": "string"},
                                  "kind": {"type": "string", "enum": ["line", "method", "exception"]},
                                  "path": {"type": "string"}, "line": {"type": "integer"},
                                  "requestedLine": {"type": "integer", "description": "The line asked for, when the breakpoint moved"},
                                  "type": {"type": "string"}, "exception": {"type": "string"},
                                  "log": {"type": "string", "description": "The expression of a logpoint"},
                                  "launches": {"type": "array", "items": {"type": "string"}, "description": "The only launches it applies to"},
                                  "breakpointsSkipped": {"type": "boolean", "description": "Skip All Breakpoints is on in Eclipse"}},
                                "required": ["id", "kind", "launches", "breakpointsSkipped"]}
                               """)
                  .getAsJsonObject();

    private static final String RUNTIME_EXCEPTION = "java.lang.RuntimeException";
    private static final String ERROR             = "java.lang.Error";

    /// Where a line or method breakpoint goes.
    private record Target(IResource file, //
                          String typeName,
                          int line) {
    }

    private final Environment environment;

    public SetBreakpointTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.DEBUG, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        String path = arguments.optionalString("path");
        Integer line = arguments.optionalInteger("line");
        String symbol = arguments.optionalString("symbol");
        String exception = arguments.optionalString("exception");

        int forms = (path != null || line != null ? 1 : 0) + (symbol != null ? 1 : 0) + (exception != null ? 1 : 0);
        if (forms != 1) {
            throw new ToolFailure("Name exactly one of: path and line, symbol, or exception.");
        }

        Debugger debugger = this.environment.debugger();
        List<LaunchRegistry.Entry> launches = launches(arguments.strings("launches"), debugger);
        Set<String> scope = launches.isEmpty() ? null
                                               : launches.stream() //
                                                         .map(LaunchRegistry.Entry::id) //
                                                         .collect(Collectors.toSet());
        String condition = arguments.optionalString("condition");
        int hitCount = arguments.integer("hitCount", 0);
        int suspendPolicy = "vm".equals(arguments.optionalString("suspendPolicy")) ? IJavaBreakpoint.SUSPEND_VM
                                                                                   : IJavaBreakpoint.SUSPEND_THREAD;
        String log = arguments.optionalString("log");
        if (log != null && log.isBlank()) {
            throw new ToolFailure("log needs an expression, such as \"total=\" + total.");
        }
        if (log != null && arguments.has("suspendPolicy")) {
            throw new ToolFailure("A logpoint does not stop, so it takes no suspendPolicy.");
        }

        PathContext paths = this.environment.paths();
        JsonObject json = new JsonObject();
        StringBuilder text = new StringBuilder();
        String id;
        try {
            if (exception != null) {
                if (condition != null) {
                    throw new ToolFailure("An exception breakpoint takes no condition.");
                }
                if (log != null) {
                    throw new ToolFailure("An exception breakpoint cannot log. Set a logpoint on a line instead.");
                }

                id = exceptionBreakpoint(debugger.breakpoints(),
                                         scope,
                                         exception,
                                         arguments.bool("caught", true),
                                         arguments.bool("uncaught", true),
                                         hitCount,
                                         suspendPolicy);
                json.addProperty("kind", "exception");
                json.addProperty("exception", exception);
                text.append("Set %s on %s.".formatted(id, exception));
            }
            else {
                Target target;
                String kind;
                if (symbol != null) {
                    target = methodEntry(symbol, paths);
                    kind = "method";
                }
                else {
                    if (path == null || line == null) {
                        throw new ToolFailure("A line breakpoint needs both path and line.");
                    }

                    target = lineTarget(path, line, paths);
                    kind = "line";
                }

                id = lineBreakpoint(debugger.breakpoints(), scope, target, condition, hitCount, suspendPolicy, log);
                String clientPath = paths.output(target.file());
                json.addProperty("kind", kind);
                json.addProperty("path", clientPath);
                json.addProperty("line", target.line());
                json.addProperty("type", target.typeName());
                if (log == null) {
                    text.append("Set %s at %s:%d.".formatted(id, clientPath, target.line()));
                }
                else {
                    json.addProperty("log", log);
                    text.append("Set logpoint %s at %s:%d. It does not stop; read_logpoints returns its hits."
                        .formatted(id, clientPath, target.line()));
                }
                if (line != null && line != target.line()) {
                    json.addProperty("requestedLine", line);
                    text.append(" Line %d has no code, so it moved to line %d.".formatted(line, target.line()));
                }
            }
        }
        catch (CoreException e) {
            throw new ToolFailure("Eclipse could not set the breakpoint: " + e.getStatus().getMessage());
        }

        List<String> added = launches.stream() //
                                     .map(LaunchRegistry.Entry::id) //
                                     .toList();
        boolean skipped = DebugPlugin.getDefault().getBreakpointManager().isEnabled() == false;

        json.addProperty("id", id);
        json.add("launches", Json.strings(added));
        json.addProperty("breakpointsSkipped", skipped);

        if (added.isEmpty() == false) {
            text.append(" It applies to %s only.".formatted(String.join(", ", added)));
        }
        if (skipped) {
            text.append(" Skip All Breakpoints is on in Eclipse, so no breakpoint stops until the user turns it off.");
        }

        return ToolResult.of(text.toString(), json);
    }

    private static List<LaunchRegistry.Entry> launches(List<String> ids, //
                                                       Debugger debugger) throws ToolFailure {
        List<LaunchRegistry.Entry> entries = new ArrayList<>();
        for (String id : ids) {
            LaunchRegistry.Entry entry = DebugTools.debuggable(id, debugger);
            if (entry.launch().getDebugTargets().length == 0) {
                throw new ToolFailure("%s was not started in debug mode, so no breakpoint applies to it.".formatted(id));
            }
            entries.add(entry);
        }

        return entries;
    }

    private static Target lineTarget(String path, //
                                     int line,
                                     PathContext paths) throws ToolFailure, CoreException {
        ICompilationUnit unit = SymbolResolver.compilationUnit(path, paths);
        Freshness.ensureText(unit.getResource(), new NullProgressMonitor());

        LineLocator.Location location = LineLocator.codeLine(parse(unit), line);
        if (location == null) {
            throw new ToolFailure(("Line %d of %s has no code, and no code follows it in the same method or "
                                   + "initializer.").formatted(line, path));
        }

        return new Target(unit.getResource(), typeName(unit, location.offset()), location.line());
    }

    private static Target methodEntry(String symbol, //
                                      PathContext paths) throws ToolFailure, CoreException {
        IJavaElement element =
            SymbolResolver.resolve(SymbolAddress.parse(symbol), paths, new SourceLines(), new NullProgressMonitor());
        if (element instanceof IMethod == false) {
            throw new ToolFailure(symbol + " is not a method or constructor.");
        }

        IMethod method = (IMethod) element;

        ICompilationUnit unit = method.getCompilationUnit();
        ISourceRange range = method.getSourceRange();
        if (unit == null || SourceRange.isAvailable(range) == false) {
            throw new ToolFailure(symbol + " has no source in the workspace. Set the breakpoint on a line instead.");
        }

        CompilationUnit ast = parse(unit);
        int declarationLine = ast.getLineNumber(method.getNameRange().getOffset());
        LineLocator.Location location = LineLocator.codeLine(ast, declarationLine);
        int end = ast.getLineNumber(range.getOffset() + range.getLength() - 1);
        if (location == null || location.line() > end) {
            throw new ToolFailure(symbol + " has no body. Set the breakpoint in a method that implements it.");
        }

        return new Target(unit.getResource(), typeName(unit, location.offset()), location.line());
    }

    private static String lineBreakpoint(AgentBreakpoints breakpoints,
                                         @Nullable Set<String> scope,
                                         Target target,
                                         @Nullable String condition,
                                         int hitCount,
                                         int suspendPolicy,
                                         @Nullable String log) throws CoreException {
        return breakpoints.create(attributes -> {
            if (log != null) {
                attributes.put(AgentBreakpoints.ATTRIBUTE_LOG, log);
            }

            return JDIDebugModel.createLineBreakpoint(target.file(),
                                                      target.typeName(),
                                                      target.line(),
                                                      -1,
                                                      -1,
                                                      hitCount,
                                                      false,
                                                      attributes);
        },
                                  (IJavaLineBreakpoint breakpoint) -> {
                                      breakpoint.setSuspendPolicy(suspendPolicy);
                                      if (condition != null) {
                                          breakpoint.setCondition(condition);
                                          breakpoint.setConditionSuspendOnTrue(true);
                                          breakpoint.setConditionEnabled(true);
                                      }
                                  },
                                  scope);
    }

    private static String exceptionBreakpoint(AgentBreakpoints breakpoints,
                                              @Nullable Set<String> scope,
                                              String exception,
                                              boolean caught,
                                              boolean uncaught,
                                              int hitCount,
                                              int suspendPolicy) throws ToolFailure, CoreException {
        boolean checked = isChecked(exceptionType(exception));
        IResource root = ResourcesPlugin.getWorkspace().getRoot();
        return breakpoints.create(attributes -> JDIDebugModel.createExceptionBreakpoint(root,
                                                                                        exception,
                                                                                        caught,
                                                                                        uncaught,
                                                                                        checked,
                                                                                        false,
                                                                                        attributes),
                                  breakpoint -> {
                                      breakpoint.setSuspendPolicy(suspendPolicy);
                                      if (hitCount > 0) {
                                          breakpoint.setHitCount(hitCount);
                                      }
                                  },
                                  scope);
    }

    /// The exception type, looked up in every open Java project and its libraries.
    private static IType exceptionType(String name) throws ToolFailure, JavaModelException {
        for (IJavaProject project : JavaCore.create(ResourcesPlugin.getWorkspace().getRoot()).getJavaProjects()) {
            IType type = project.findType(name);
            if (type != null && type.exists()) {
                return type;
            }
        }

        throw new ToolFailure(("No open Java project knows the type %s. Name an exception type by its fully "
                               + "qualified name, such as java.lang.IllegalStateException.").formatted(name));
    }

    private static boolean isChecked(IType type) throws JavaModelException {
        String name = type.getFullyQualifiedName('.');
        if (name.equals(RUNTIME_EXCEPTION) || name.equals(ERROR)) {
            return false;
        }

        ITypeHierarchy hierarchy = type.newSupertypeHierarchy(new NullProgressMonitor());
        for (IType supertype : hierarchy.getAllSuperclasses(type)) {
            String superName = supertype.getFullyQualifiedName('.');
            if (superName.equals(RUNTIME_EXCEPTION) || superName.equals(ERROR)) {
                return false;
            }
        }

        return true;
    }

    /// The binary name of the nearest named type around an offset, such as `com.x.Outer$Inner`. A line in a local or
    /// anonymous class belongs to the named type around it, whose breakpoint covers those classes too.
    private static String typeName(ICompilationUnit unit, //
                                   int offset) throws ToolFailure, JavaModelException {
        IJavaElement element = unit.getElementAt(offset);
        IType type = element == null ? null : (IType) element.getAncestor(IJavaElement.TYPE);
        while (type != null && (type.isAnonymous() || type.isLocal())) {
            IJavaElement parent = type.getParent();
            type = parent == null ? null : (IType) parent.getAncestor(IJavaElement.TYPE);
        }

        if (type == null) {
            throw new ToolFailure("The line is not inside a type.");
        }

        return type.getFullyQualifiedName('$');
    }

    private static CompilationUnit parse(ICompilationUnit unit) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setSource(unit);
        parser.setResolveBindings(false);
        return (CompilationUnit) parser.createAST(new NullProgressMonitor());
    }
}
