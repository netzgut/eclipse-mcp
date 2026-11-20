package net.netzgut.eclipse.mcp.internal.tools.execute;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.eclipse.Freshness;
import net.netzgut.eclipse.mcp.internal.eclipse.JUnitRuns;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.Launches;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.UnsavedFiles;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.RunOptions;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Stops;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.SourceLines;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.SymbolResolver;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.debug.RunOptionArguments;
import net.netzgut.eclipse.mcp.internal.tools.debug.StopJson;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `run_tests`: runs JUnit tests of a class, a method, a package, a source folder or a project, and waits for the
/// results.
///
/// The run is an agent launch: `read_console` shows its output and `terminate` stops it.
@NullMarked
public final class RunTestsTool extends BaseTool {

    /// Passed and skipped tests beyond this many are counted, not listed.
    static final int LISTED_OTHERS = 100;

    private static final String NAME  = "run_tests";
    private static final String TITLE = "Run Tests";

    private static final String DESCRIPTION =
        "Runs JUnit 5 or 6 tests in Eclipse and waits for the results: each test with passed, failed, "
                                              + "error or skipped, its duration, and a trimmed failure trace. Name a test class or method with "
                                              + "symbol (com.x.FooTest or com.x.FooTest#testBar), or a test file, package folder, source folder or "
                                              + "project with path. A method with parameters takes them: com.x.FooTest#check(String). Failed tests "
                                              + "and errors are listed in full, also failures of a class itself; passed and skipped tests beyond "
                                              + LISTED_OTHERS
                                              + " are counted only. Refused while the project has compile errors. The run also "
                                              + "shows in the JUnit view. debug runs the tests in debug mode and needs the debug tier: the call also "
                                              + "returns at the first stop, with the stop and the launch id; resume continues, and get_test_results "
                                              + "reads the results later. In debug mode timeoutSeconds ends the call, not the run.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "symbol": {"type": "string", "description": "Test class or method, such as com.x.FooTest or com.x.FooTest#testBar"},
           "path": {"type": "string", "description": "Test file, package folder, source folder or project; absolute client path or /project/... path"},
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800,
                              "description": "Stop the run after this long and return what finished; default 300. In debug mode only the call ends"},
           "debug": {"type": "boolean", "description": "Run in debug mode; default false"},
           %s},
         "additionalProperties": false}
        """.formatted(RunOptionArguments.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA = outputSchema();

    private final Environment environment;

    public RunTestsTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.BUILD, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    /// The output schema, shared with `get_test_results`.
    static JsonObject outputSchema() {
        JsonObject schema =
            ListResult.outputSchema("tests",
                                    """
                                    {"type": "object", "properties": {"className": {"type": "string"}, "name": {"type": "string"},
                                     "outcome": {"type": "string", "enum": ["failed", "error", "skipped", "passed"]},
                                     "seconds": {"type": "number"}, "trace": {"type": "string"}},
                                     "required": ["className", "name", "outcome"]}""");

        JsonObject properties = schema.getAsJsonObject("properties");
        for (String count : List.of("passed", "failed", "errors", "skipped")) {
            properties.add(count, typed("integer"));
        }

        properties.add("launch", typed("string"));
        properties.add("finished", typed("boolean"));
        properties.add("stop", JsonParser.parseString(StopJson.STOP_SCHEMA));

        return schema;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        // Checked before the build, which can take minutes
        boolean debug = arguments.bool("debug", false);
        RunOptions options = RunOptions.DEFAULT;
        if (debug) {
            if (this.environment.settings().get().tiers().contains(Tier.DEBUG) == false) {
                throw new ToolFailure("debug needs the debug tier. The user can switch it on in Preferences > MCP "
                                      + "Server.");
            }

            options = RunOptionArguments.parse(arguments, this.environment.debugger().breakpoints());
        }
        else if (arguments.has("breakpoints") || arguments.has("userBreakpoints")) {
            throw new ToolFailure("breakpoints and userBreakpoints apply with debug only.");
        }

        PathContext paths = this.environment.paths();
        Jobs.Deadline deadline = Jobs.deadline(arguments.optionalInteger("timeoutSeconds"));
        JUnitRuns.Target target;
        ILaunchConfigurationWorkingCopy configuration;
        try {
            target = target(arguments, paths, Jobs.monitor(context, deadline));
            Freshness.ensure(List.of(target.project().getProject()),
                             Freshness.Build.ALLOWED,
                             Jobs.monitor(context, deadline));
            configuration = JUnitRuns.configuration(target);
            Launches.requireNoErrors(configuration, paths);
        }
        catch (CoreException e) {
            throw new ToolFailure("Cannot prepare the test run: " + e.getStatus().getMessage());
        }
        catch (OperationCanceledException _) {
            return ToolResult.error("Cancelled.");
        }

        AtomicReference<LaunchRegistry.@Nullable Entry> entry = new AtomicReference<>();
        LaunchRegistry launches = this.environment.launches();
        Stops stops = this.environment.debugger().stops();
        String mode = debug ? ILaunchManager.DEBUG_MODE : ILaunchManager.RUN_MODE;
        IProject project = target.project().getProject();
        Runnable withdraw = launches.expectAgent(configuration.getName(), options);
        Jobs.Outcome<JUnitRuns.Run> outcome;
        try {
            outcome = Jobs.run("Tests " + target.label(), null, context, deadline, monitor -> {
                JUnitRuns.Live live = JUnitRuns.start(configuration, mode, target.label(), project, monitor);
                ILaunch launch = live.snapshot().launch();
                entry.set(launches.markAgent(launch));
                launches.attachTestRun(live);
                if (debug) {
                    return JUnitRuns.await(live, monitor, () -> stops.of(launch).isEmpty() == false, false);
                }

                try {
                    return JUnitRuns.await(live, monitor, () -> false, true);
                }
                finally {
                    live.close();
                }
            });
        }
        catch (ToolFailure | RuntimeException e) {
            withdraw.run();
            throw e;
        }

        if (outcome instanceof Jobs.Outcome.StillRunning<JUnitRuns.Run> == false) {
            // Whatever did not start by now never will; a user launch must not take its place
            withdraw.run();
        }

        JUnitRuns.@Nullable Run run = Jobs.value(outcome);

        if (run == null) {
            return ToolResult.error("The test run of %s was stopped.".formatted(target.label()));
        }

        boolean timedOut = outcome instanceof Jobs.Outcome.TimedOut;
        Stops.Stop stop = null;
        if (debug && stops.of(run.launch()).isEmpty() == false) {
            stop = stops.of(run.launch()).getFirst();
        }

        return result(target.label(), project, run, entry.get(), timedOut, debug, stop, this.environment);
    }

    /// The results of a run, shared with `get_test_results`.
    ///
    /// @param debug whether a timeout left the run going rather than stopping it
    /// @param stop the first stop of a debug run, absent when it did not stop
    static ToolResult result(String label,
                             IProject project,
                             JUnitRuns.Run run,
                             LaunchRegistry.@Nullable Entry entry,
                             boolean timedOut,
                             boolean debug,
                             Stops.@Nullable Stop stop,
                             Environment environment) {
        List<JUnitRuns.TestCase> tests = new ArrayList<>(run.tests());
        tests.sort(Comparator.comparing(JUnitRuns.TestCase::outcome) //
                             .thenComparing(JUnitRuns.TestCase::className) //
                             .thenComparing(JUnitRuns.TestCase::name));

        long passed = count(tests, JUnitRuns.Outcome.PASSED);
        long failed = count(tests, JUnitRuns.Outcome.FAILED);
        long errors = count(tests, JUnitRuns.Outcome.ERROR);
        long skipped = count(tests, JUnitRuns.Outcome.SKIPPED);
        double seconds = tests.stream().mapToDouble(JUnitRuns.TestCase::seconds).sum();

        String summary =
            String.format(Locale.ROOT,
                          "%s: %d tests, %d passed, %d failed, %d errors, %d skipped, " + "%.1f s test time.",
                          label,
                          tests.size(),
                          passed,
                          failed,
                          errors,
                          skipped,
                          seconds);
        List<JUnitRuns.TestCase> listed = new ArrayList<>();
        int others = 0;
        for (JUnitRuns.TestCase test : tests) {
            boolean failure = test.outcome() == JUnitRuns.Outcome.FAILED || test.outcome() == JUnitRuns.Outcome.ERROR;
            if (failure || others < LISTED_OTHERS) {
                listed.add(test);
            }

            if (failure == false) {
                others++;
            }
        }

        Page<JUnitRuns.TestCase> page = new Page<>(listed, 0, tests.size(), null, false);
        ListResult<JUnitRuns.TestCase> result = ListResult.of(page, "tests") //
                                                          .summary(summary) //
                                                          .extra("passed", new JsonPrimitive(passed)) //
                                                          .extra("failed", new JsonPrimitive(failed)) //
                                                          .extra("errors", new JsonPrimitive(errors)) //
                                                          .extra("skipped", new JsonPrimitive(skipped)) //
                                                          .extra("finished", new JsonPrimitive(run.finished())) //
                                                          .line(RunTestsTool::line) //
                                                          .json(RunTestsTool::json);
        String launchId = "";
        if (entry != null) {
            launchId = entry.id();
            result.extra("launch", new JsonPrimitive(launchId));
        }

        if (stop != null) {
            StringBuilder text = new StringBuilder();
            try {
                StopJson.Rendered rendered = StopJson.render(stop, environment.paths(), environment.debugger());
                result.extra("stop", StopJson.json(rendered));
                text.append(StopJson.text(rendered));
            }
            catch (DebugException _) {
                text.append(stop.id());
            }

            result.note(("The run stopped: %s. The list holds the tests that finished before. resume continues, "
                         + "and get_test_results with launch %s reads the results once the run has ended.").formatted(text,
                                                                                                                      launchId));
        }
        else if (timedOut && debug) {
            result.note(("The time ran out, and the run goes on. The list holds the tests that finished so far. "
                         + "get_test_results with launch %s waits for the rest; terminate ends the run.").formatted(launchId));
        }
        else if (timedOut) {
            result.note("The run was stopped when the time ran out. The list holds the tests that finished before. "
                        + "Pass a larger timeoutSeconds, up to %d.".formatted(Jobs.MAX_TIMEOUT.toSeconds()));
        }
        else if (run.finished() == false && run.launch().isTerminated() == false) {
            result.note(("The run has not ended. The list holds the tests that finished so far. get_test_results "
                         + "with launch %s and waitSeconds waits for the rest.").formatted(launchId));
        }
        else if (run.finished() == false) {
            result.note(("The test VM ended before JUnit reported the end of the run. read_console with launch %s "
                         + "shows why.").formatted(launchId));
        }

        if (listed.size() < tests.size()) {
            result.note(("%d passed or skipped tests are counted above but not listed. Run a class or method to see "
                         + "them.").formatted(tests.size() - listed.size()));
        }

        if (tests.isEmpty() && run.finished()) {
            result.note("JUnit found no tests for " + label + ".");
        }

        String unsaved = UnsavedFiles.runNote(project, environment.paths());
        if (unsaved != null) {
            result.note(unsaved);
        }

        return result.build();
    }

    /// The tests the arguments name.
    private static JUnitRuns.Target target(Arguments arguments,
                                           PathContext paths,
                                           IProgressMonitor monitor) throws ToolFailure, CoreException {
        String symbol = arguments.optionalString("symbol");
        String path = arguments.optionalString("path");
        if (symbol != null && path == null) {
            Freshness.ensureWorkspace(Freshness.Build.ALLOWED, monitor);
            IJavaElement element = SymbolResolver.resolve(SymbolAddress.parse(symbol), //
                                                          paths,
                                                          new SourceLines(),
                                                          monitor);
            return switch (element) {
                case IMethod method when method.getDeclaringType() != null -> new JUnitRuns.Target(method.getJavaProject(),
                                                                                                   method.getDeclaringType(),
                                                                                                   method,
                                                                                                   null,
                                                                                                   method.getDeclaringType()
                                                                                                         .getElementName()
                                                                                                         + "#"
                                                                                                         + method.getElementName());
                case IType type -> new JUnitRuns.Target(type.getJavaProject(), type, null, null, type.getElementName());
                default -> throw new ToolFailure(symbol + " is no test class or method.");
            };
        }

        if (symbol != null || path == null) {
            throw new ToolFailure("Pass either symbol, such as com.x.FooTest#testBar, or path.");
        }

        IResource resource = paths.resource(path);
        Freshness.ensure(List.of(resource), Freshness.Build.ALLOWED, monitor);
        IJavaElement element = JavaCore.create(resource);
        return switch (element) {
            case ICompilationUnit unit when unit.findPrimaryType() != null -> new JUnitRuns.Target(unit.getJavaProject(),
                                                                                                   unit.findPrimaryType(),
                                                                                                   null,
                                                                                                   null,
                                                                                                   unit.findPrimaryType()
                                                                                                       .getElementName());
            case IPackageFragment fragment -> new JUnitRuns.Target(fragment.getJavaProject(),
                                                                   null,
                                                                   null,
                                                                   fragment,
                                                                   "package " + fragment.getElementName());
            case IPackageFragmentRoot root -> new JUnitRuns.Target(root.getJavaProject(),
                                                                   null,
                                                                   null,
                                                                   root,
                                                                   root.getJavaProject().getElementName()
                                                                         + "/"
                                                                         + root.getElementName());
            case IJavaProject javaProject when javaProject.exists() -> new JUnitRuns.Target(javaProject,
                                                                                            null,
                                                                                            null,
                                                                                            javaProject,
                                                                                            javaProject.getElementName());
            case null, default -> throw new ToolFailure(path
                                                        + " is no Java test file, package, source folder or Java project.");
        };
    }

    private static long count(List<JUnitRuns.TestCase> tests, JUnitRuns.Outcome outcome) {
        return tests.stream() //
                    .filter(test -> test.outcome() == outcome) //
                    .count();
    }

    private static String line(JUnitRuns.TestCase test) {
        String line = String.format(Locale.ROOT,
                                    "%s %s.%s (%.3f s)",
                                    test.outcome().name(),
                                    test.className(),
                                    test.name(),
                                    test.seconds());
        if (test.trace().isEmpty()) {
            return line;
        }

        return line + "\n" + test.trace().indent(2).stripTrailing();
    }

    private static JsonObject json(JUnitRuns.TestCase test) {
        JsonObject json = new JsonObject();
        json.addProperty("className", test.className());
        json.addProperty("name", test.name());
        json.addProperty("outcome", test.outcome().name().toLowerCase(Locale.ROOT));
        json.addProperty("seconds", test.seconds());

        if (test.trace().isEmpty() == false) {
            json.addProperty("trace", test.trace());
        }

        return json;
    }

    private static JsonObject typed(String type) {
        JsonObject json = new JsonObject();
        json.addProperty("type", type);
        return json;
    }
}
