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
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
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
import org.eclipse.jdt.debug.core.IJavaClassPrepareBreakpoint;
import org.eclipse.jdt.debug.core.IJavaLineBreakpoint;
import org.eclipse.jdt.debug.core.IJavaWatchpoint;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.eclipse.jdt.internal.debug.core.model.JDIDebugTarget;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.jdi.VirtualMachine;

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

/// `set_breakpoint`: an agent breakpoint on a line, at a method's entry, on an exception, on a field, or on the loading
/// of a class.
@NullMarked
public final class SetBreakpointTool extends BaseTool {

    private static final String NAME  = "set_breakpoint";
    private static final String TITLE = "Set Breakpoint";

    private static final String DESCRIPTION =
        "Sets a breakpoint and returns its id, such as B1. Name a line with path and line, a method's entry with "
                                              + "symbol (com.x.Foo#bar(String)), an exception type with exception, a field with field "
                                              + "(com.x.Foo#count), or a class whose loading stops with classLoad (com.x.Foo). A field breakpoint, a "
                                              + "watchpoint, stops where the field is written (modification, default true) or read (access, default "
                                              + "false); a compile-time constant is refused. A class load breakpoint stops when the class is prepared, in the "
                                              + "thread that loads it, and not for a class a running launch has loaded already; it takes no "
                                              + "condition and no log. A line without code moves to the "
                                              + "next line with code in the same method; the result names it. condition is a Java expression: the "
                                              + "breakpoint stops only where it is true. hitCount stops at the nth hit only. suspendPolicy vm stops every "
                                              + "thread instead of the hitting one. It applies to launches the agent may debug only. With launches, it "
                                              + "applies to those running debug launches only, whatever their breakpoints list says. Without launches, it "
                                              + "applies to every launch started without a breakpoints list, running or later. log makes a line, method or field "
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
           "field": {"type": "string", "description": "Field for a watchpoint, such as com.x.Foo#count"},
           "modification": {"type": "boolean", "description": "Watchpoint: stop where the field is written; default true"},
           "access": {"type": "boolean", "description": "Watchpoint: stop where the field is read; default false"},
           "classLoad": {"type": "string", "description": "Qualified type name, such as com.x.Foo; stop when the class is loaded"},
           "condition": {"type": "string", "description": "Java expression; stop only where it is true. Not for an exception or class load breakpoint"},
           "hitCount": {"type": "integer", "minimum": 1, "description": "Stop at the nth hit only"},
           "suspendPolicy": {"type": "string", "enum": ["thread", "vm"], "description": "Default thread"},
           "log": {"type": "string", "description": "Java expression evaluated at each hit instead of stopping, such as \\"total=\\" + total. Not for an exception or class load breakpoint"},
           "launches": {"type": "array", "items": {"type": "string"},
                        "description": "The only running debug launches it applies to, such as L4"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  "id": {"type": "string"},
                                  "kind": {"type": "string", "enum": ["line", "method", "exception", "watchpoint", "classLoad"]},
                                  "path": {"type": "string"}, "line": {"type": "integer"},
                                  "requestedLine": {"type": "integer", "description": "The line asked for, when the breakpoint moved"},
                                  "type": {"type": "string"}, "exception": {"type": "string"},
                                  "field": {"type": "string", "description": "The field of a watchpoint"},
                                  "modification": {"type": "boolean"}, "access": {"type": "boolean"},
                                  "log": {"type": "string", "description": "The expression of a logpoint"},
                                  "launches": {"type": "array", "items": {"type": "string"}, "description": "The only launches it applies to"},
                                  "notes": {"type": "array", "items": {"type": "string"}},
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

    /// Where a watchpoint or class load breakpoint goes: the file of the source in the workspace, or the workspace root
    /// for a type of a library.
    ///
    /// @param line the line of the declaration, or -1 without source
    /// @param start the start of the declaration's name, or -1 without source
    /// @param end the end of the declaration's name, or -1 without source
    private record Declaration(IResource resource, //
                               int line,
                               int start,
                               int end) {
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
        String field = arguments.optionalString("field");
        String classLoad = arguments.optionalString("classLoad");

        int forms = (path != null || line != null ? 1 : 0)
                    + (symbol != null ? 1 : 0)
                    + (exception != null ? 1 : 0)
                    + (field != null ? 1 : 0)
                    + (classLoad != null ? 1 : 0);
        if (forms != 1) {
            throw new ToolFailure("Name exactly one of: path and line, symbol, exception, field, or classLoad.");
        }
        if (field == null && (arguments.has("modification") || arguments.has("access"))) {
            throw new ToolFailure("modification and access apply to a watchpoint only, set with field.");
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
            else if (field != null) {
                boolean modification = arguments.bool("modification", true);
                boolean access = arguments.bool("access", false);
                if (modification == false && access == false) {
                    throw new ToolFailure("A watchpoint stops on modification, access or both; both are false.");
                }

                IField resolved = field(field, paths);
                IType declaring = resolved.getDeclaringType();
                String typeName = declaring.getFullyQualifiedName('$');
                Declaration declaration = declaration(declaring, resolved.getNameRange());
                id = watchpoint(debugger.breakpoints(),
                                scope,
                                typeName,
                                resolved.getElementName(),
                                declaration,
                                modification,
                                access,
                                condition,
                                hitCount,
                                suspendPolicy,
                                log);

                json.addProperty("kind", "watchpoint");
                json.addProperty("field", resolved.getElementName());
                json.addProperty("type", typeName);
                declared(json, declaration, paths);
                json.addProperty("modification", modification);
                json.addProperty("access", access);
                String on = modification && access ? "written or read" : modification ? "written" : "read";
                String where = "%s.%s".formatted(typeName, resolved.getElementName());
                if (log == null) {
                    text.append("Set watchpoint %s on %s. It stops where the field is %s.".formatted(id, where, on));
                }
                else {
                    json.addProperty("log", log);
                    text.append(("Set logpoint %s on %s. It logs where the field is %s and does not stop; read_logpoints "
                                 + "returns its hits.").formatted(id, where, on));
                }
            }
            else if (classLoad != null) {
                if (condition != null) {
                    throw new ToolFailure("A class load breakpoint takes no condition: Eclipse does not evaluate one when a "
                                          + "class is loaded.");
                }
                if (log != null) {
                    throw new ToolFailure("A class load breakpoint cannot log: Eclipse does not evaluate an expression when a "
                                          + "class is loaded.");
                }

                IType type = classType(classLoad, paths);
                String typeName = type.getFullyQualifiedName('$');
                Declaration declaration = declaration(type, type.getNameRange());
                id = classLoadBreakpoint(debugger.breakpoints(), scope, type, declaration, hitCount, suspendPolicy);

                json.addProperty("kind", "classLoad");
                json.addProperty("type", typeName);
                declared(json, declaration, paths);
                text.append("Set %s on loading %s. It stops when the class is prepared.".formatted(id, typeName));

                List<String> loadedIn = loadedIn(typeName, launches.isEmpty() ? running(debugger) : launches);
                if (loadedIn.isEmpty() == false) {
                    String note = ("%s is loaded already in %s, so it stops there only if another class loader loads "
                                   + "it again.").formatted(typeName, String.join(", ", loadedIn));
                    json.add("notes", Json.strings(List.of(note)));
                    text.append(' ').append(note);
                }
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

    /// The running debug launches the agent may debug.
    private static List<LaunchRegistry.Entry> running(Debugger debugger) {
        return debugger.launches()
                       .entries()
                       .stream()
                       .filter(entry -> entry.launch().isTerminated() == false)
                       .filter(debugger::mayDebug)
                       .toList();
    }

    /// The ids of the launches whose JVM has loaded the class, given by its binary name such as `com.x.Foo$Bar`.
    private static List<String> loadedIn(String typeName, //
                                         List<LaunchRegistry.Entry> entries) {
        List<String> loaded = new ArrayList<>();
        for (LaunchRegistry.Entry entry : entries) {
            for (IDebugTarget target : entry.launch().getDebugTargets()) {
                if (target instanceof JDIDebugTarget jdi
                    && jdi.isTerminated() == false
                    && jdi.getVM() instanceof VirtualMachine vm) {
                    try {
                        if (vm.classesByName(typeName).isEmpty() == false) {
                            loaded.add(entry.id());
                            break;
                        }
                    }
                    catch (RuntimeException _) {
                        // A JVM that ended or did not answer tells nothing
                    }
                }
            }
        }

        return loaded;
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

    /// The field a watchpoint names, in its type or a supertype.
    private static IField field(String field, //
                                PathContext paths) throws ToolFailure, CoreException {
        SymbolAddress.Qualified address = SymbolAddress.parse(field);
        String member = address.member();
        if (member == null || address.parameters() != null) {
            throw new ToolFailure("field names a field by its type and name, such as com.x.Foo#count; %s is none."
                .formatted(field));
        }

        IJavaElement element = SymbolResolver.resolve(new SymbolAddress.Qualified(address.type(), null, null),
                                                      paths,
                                                      new SourceLines(),
                                                      new NullProgressMonitor());
        if (element instanceof IType == false) {
            throw new ToolFailure(address.type() + " is not a type.");
        }

        IType type = (IType) element;
        List<IType> types = new ArrayList<>();
        types.add(type);
        types.addAll(List.of(type.newSupertypeHierarchy(new NullProgressMonitor()).getAllSupertypes(type)));
        List<String> names = new ArrayList<>();
        for (IType candidate : types) {
            IField found = candidate.getField(member);
            if (found.exists()) {
                if (found.getConstant() != null) {
                    throw new ToolFailure(("%s.%s is a compile-time constant. The compiler copies its value into the code "
                                           + "that reads it, so the JVM never reads or writes the field, and a watchpoint "
                                           + "on it never stops.").formatted(candidate.getFullyQualifiedName('.'),
                                                                             member));
                }

                return found;
            }
            for (IField known : candidate.getFields()) {
                names.add(known.getElementName());
            }
        }

        String typeName = type.getFullyQualifiedName('.');
        if (names.isEmpty()) {
            throw new ToolFailure("%s and its supertypes have no fields.".formatted(typeName));
        }

        throw new ToolFailure("%s and its supertypes have no field %s. Their fields are: %s."
            .formatted(typeName, member, String.join(", ", names)));
    }

    /// The type a class load breakpoint names, by its qualified name.
    private static IType classType(String name, //
                                   PathContext paths) throws ToolFailure, CoreException {
        SymbolAddress.Qualified address = SymbolAddress.parse(name);
        if (address.member() != null || address.type().contains(".") == false) {
            throw new ToolFailure("classLoad names a class by its qualified name, such as com.x.Foo; %s is none."
                .formatted(name));
        }

        IJavaElement element = SymbolResolver.resolve(address, paths, new SourceLines(), new NullProgressMonitor());
        if (element instanceof IType type) {
            return type;
        }

        throw new ToolFailure(name + " is not a type.");
    }

    /// Where the declaration of a member of `type` is: its file and the line of its name, or the workspace root
    /// without source in the workspace.
    private static Declaration declaration(IType type, //
                                           @Nullable ISourceRange name) throws JavaModelException {
        ICompilationUnit unit = type.getCompilationUnit();
        IResource resource = unit == null ? null : unit.getResource();
        if (unit == null || resource == null || name == null || SourceRange.isAvailable(name) == false) {
            return new Declaration(ResourcesPlugin.getWorkspace().getRoot(), -1, -1, -1);
        }

        CompilationUnit ast = parse(unit);
        return new Declaration(resource,
                               ast.getLineNumber(name.getOffset()),
                               name.getOffset(),
                               name.getOffset() + name.getLength());
    }

    /// Adds the path and line of a declaration with source in the workspace.
    private static void declared(JsonObject json, //
                                 Declaration declaration,
                                 PathContext paths) {
        if (declaration.resource().getType() == IResource.FILE) {
            json.addProperty("path", paths.output(declaration.resource()));
            json.addProperty("line", declaration.line());
        }
    }

    private static String watchpoint(AgentBreakpoints breakpoints,
                                     @Nullable Set<String> scope,
                                     String typeName,
                                     String fieldName,
                                     Declaration declaration,
                                     boolean modification,
                                     boolean access,
                                     @Nullable String condition,
                                     int hitCount,
                                     int suspendPolicy,
                                     @Nullable String log) throws CoreException {
        return breakpoints.create(attributes -> {
            if (log != null) {
                attributes.put(AgentBreakpoints.ATTRIBUTE_LOG, log);
            }

            return JDIDebugModel.createWatchpoint(declaration.resource(),
                                                  typeName,
                                                  fieldName,
                                                  declaration.line(),
                                                  declaration.start(),
                                                  declaration.end(),
                                                  hitCount,
                                                  false,
                                                  attributes);
        },
                                  (IJavaWatchpoint breakpoint) -> {
                                      breakpoint.setModification(modification);
                                      breakpoint.setAccess(access);
                                      breakpoint.setSuspendPolicy(suspendPolicy);
                                      if (condition != null) {
                                          breakpoint.setCondition(condition);
                                          breakpoint.setConditionSuspendOnTrue(true);
                                          breakpoint.setConditionEnabled(true);
                                      }
                                  },
                                  scope);
    }

    private static String classLoadBreakpoint(AgentBreakpoints breakpoints,
                                              @Nullable Set<String> scope,
                                              IType type,
                                              Declaration declaration,
                                              int hitCount,
                                              int suspendPolicy) throws CoreException {
        int memberType = type.isInterface() ? IJavaClassPrepareBreakpoint.TYPE_INTERFACE
                                            : IJavaClassPrepareBreakpoint.TYPE_CLASS;
        return breakpoints.create(attributes -> JDIDebugModel.createClassPrepareBreakpoint(declaration.resource(),
                                                                                           type.getFullyQualifiedName('$'),
                                                                                           memberType,
                                                                                           declaration.start(),
                                                                                           declaration.end(),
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
