package net.netzgut.eclipse.mcp.internal.eclipse;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.junit.JUnitCore;
import org.eclipse.jdt.junit.TestRunListener;
import org.eclipse.jdt.junit.model.ITestCaseElement;
import org.eclipse.jdt.junit.model.ITestElement;
import org.eclipse.jdt.junit.model.ITestElementContainer;
import org.eclipse.jdt.junit.model.ITestRunSession;
import org.eclipse.jdt.junit.model.ITestSuiteElement;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// Runs JUnit tests through a temporary JUnit launch configuration, as Run As > JUnit Test does, and collects the
/// results from JDT's test run listener. The run also shows in the JUnit view.
@NullMarked
public final class JUnitRuns {

    /// What to run: a class, a method of it, or a container such as a package, source folder or project.
    ///
    /// @param type the test class, absent for a container
    /// @param method a test method of `type`, absent for all of them
    /// @param container a package, source folder or project, absent for a class
    public record Target(IJavaProject project,
                         @Nullable IType type,
                         @Nullable IMethod method,
                         @Nullable IJavaElement container,
                         String label) {
    }

    /// How a test ended.
    public enum Outcome {
        FAILED,
        ERROR,
        SKIPPED,
        PASSED
    }

    /// One test case.
    ///
    /// @param name the method, or [#CLASS_LEVEL] for a failure of the class itself, such as in `@BeforeAll`
    /// @param trace the failure trace, cut and without JUnit's own frames; empty when it passed
    public record TestCase(String className, //
                           String name,
                           Outcome outcome,
                           double seconds,
                           String trace) {
    }

    /// The result of a run.
    ///
    /// @param finished whether JUnit reported the end of the run; false when it was stopped or the VM died
    public record Run(List<TestCase> tests, //
                      boolean finished, //
                      ILaunch launch) {
    }

    /// The name of an entry for a failure of a test class itself rather than one of its tests.
    public static final String CLASS_LEVEL = "(class)";

    static final String CONFIGURATION_TYPE = "org.eclipse.jdt.junit.launchconfig";
    static final String JUNIT5             = "org.eclipse.jdt.junit.loader.junit5";
    static final String JUNIT6             = "org.eclipse.jdt.junit.loader.junit6";

    private static final String ATTR_CONTAINER    = "org.eclipse.jdt.junit.CONTAINER";
    private static final String ATTR_TEST_NAME    = "org.eclipse.jdt.junit.TESTNAME";
    private static final String ATTR_TEST_KIND    = "org.eclipse.jdt.junit.TEST_KIND";
    private static final String ATTR_KEEP_RUNNING = "org.eclipse.jdt.junit.KEEPRUNNING_ATTR";

    private static final List<String>  NOISE             = List.of("at org.junit.",
                                                                   "at org.eclipse.jdt.internal.junit",
                                                                   "at org.opentest4j.",
                                                                   "at java.base/jdk.internal.reflect.",
                                                                   "at java.base/java.lang.reflect.");
    private static final Pattern       VERSION           = Pattern.compile("(?:^|[-_])(\\d+)\\.\\d+");
    private static final int           MAX_TRACE_LINES   = 25;
    private static final long          POLL_MILLIS       = 100L;
    private static final long          AFTER_EXIT_MILLIS = 3_000L;
    private static final AtomicInteger RUNS              = new AtomicInteger();

    /// The JDT test kind of a project: JUnit 6 or 5, from the JUnit types on its build path.
    ///
    /// @throws ToolFailure when no JUnit is on the build path
    public static String testKind(IJavaProject project) throws ToolFailure, JavaModelException {
        IType jupiter = project.findType("org.junit.jupiter.api.Test");
        if (jupiter == null) {
            jupiter = project.findType("org.junit.platform.commons.annotation.Testable");
        }

        if (jupiter != null) {
            IJavaElement root = jupiter.getAncestor(IJavaElement.PACKAGE_FRAGMENT_ROOT);
            if (root != null && majorVersion(root.getPath().lastSegment()) >= 6) {
                return JUNIT6;
            }
            return JUNIT5;
        }

        throw new ToolFailure("There is no JUnit 5 or 6 on the build path of %s.".formatted(project.getElementName()));
    }

    /// The major version in a jar name such as `junit-jupiter-api-6.1.3.jar`, -1 when there is none. JUnit Platform 1.x
    /// belongs to JUnit 5, Platform 6 to JUnit 6.
    static int majorVersion(String fileName) {
        Matcher matcher = VERSION.matcher(fileName);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }

        return -1;
    }

    /// A temporary JUnit launch configuration for the target. It is not saved.
    public static ILaunchConfigurationWorkingCopy configuration(Target target) throws ToolFailure, CoreException {
        ILaunchManager manager = DebugPlugin.getDefault().getLaunchManager();
        ILaunchConfigurationType type = manager.getLaunchConfigurationType(CONFIGURATION_TYPE);
        if (type == null) {
            throw new ToolFailure("JUnit support (org.eclipse.jdt.junit.core) is not installed in this Eclipse.");
        }

        String name = "MCP %s #%d".formatted(target.label(), RUNS.incrementAndGet());
        ILaunchConfigurationWorkingCopy configuration = type.newInstance(null, name);
        configuration.setAttribute(IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME,
                                   target.project().getElementName());

        String typeName = "";
        IType testType = target.type();
        if (testType != null) {
            typeName = testType.getFullyQualifiedName('.');
        }

        configuration.setAttribute(IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, typeName);

        String container = "";
        IJavaElement containerElement = target.container();
        if (containerElement != null) {
            container = containerElement.getHandleIdentifier();
        }

        configuration.setAttribute(ATTR_CONTAINER, container);
        String kind = testKind(target.project());
        IMethod method = target.method();
        configuration.setAttribute(ATTR_TEST_NAME, method == null ? "" : testName(method));
        configuration.setAttribute(ATTR_TEST_KIND, kind);
        configuration.setAttribute(ATTR_KEEP_RUNNING, false);

        return configuration;
    }

    /// The test name JDT's launch expects for a method. A method with parameters is followed by their erased, fully
    /// qualified type names in parentheses, as `check(java.lang.String, int[])`; a nested type is named with `$`.
    static String testName(IMethod method) throws JavaModelException {
        String[] parameters = method.getParameterTypes();
        if (parameters.length == 0) {
            return method.getElementName();
        }

        List<String> names = new ArrayList<>();
        for (String parameter : parameters) {
            names.add(qualifiedType(method, parameter));
        }

        return method.getElementName() + "(" + String.join(", ", names) + ")";
    }

    /// The erased, fully qualified name of a parameter type, resolved in the method's declaring type.
    private static String qualifiedType(IMethod method, //
                                        String signature) throws JavaModelException {
        int dimensions = Signature.getArrayCount(signature);
        String element = Signature.getTypeErasure(Signature.getElementType(signature));
        String name = Signature.toString(element);
        String arrays = "[]".repeat(dimensions);

        int kind = Signature.getTypeSignatureKind(element);
        if (kind == Signature.BASE_TYPE_SIGNATURE) {
            return name + arrays;
        }

        if (kind == Signature.TYPE_VARIABLE_SIGNATURE || isTypeVariable(method, name)) {
            return "java.lang.Object" + arrays;
        }

        IType declaring = method.getDeclaringType();
        if (element.charAt(0) == Signature.C_UNRESOLVED && declaring != null) {
            String[][] resolved = declaring.resolveType(name);
            if (resolved != null && resolved.length > 0) {
                String type = resolved[0][1].replace('.', '$');
                return (resolved[0][0].isEmpty() ? type : resolved[0][0] + "." + type) + arrays;
            }
        }

        return name + arrays;
    }

    private static boolean isTypeVariable(IMethod method, //
                                          String name) throws JavaModelException {
        if (method.getTypeParameter(name).exists()) {
            return true;
        }

        IType declaring = method.getDeclaringType();
        return declaring != null && declaring.getTypeParameter(name).exists();
    }

    /// A test run while it runs. It collects each finished test until JUnit reports the end of the run, so its results
    /// can be read after the call that started it returned, such as a debug run that stopped at a breakpoint.
    ///
    /// Its listener stays registered with JUnit until [#close].
    public static final class Live {

        private final String               name;
        private final String               label;
        private final IProject             project;
        private final List<TestCase>       tests     = new CopyOnWriteArrayList<>();
        private final AtomicBoolean        finished  = new AtomicBoolean();
        private final TestRunListener      listener;
        private volatile @Nullable ILaunch launch;
        private volatile long              exitedAt;
        private volatile boolean           listening = true;

        private Live(String name, //
                     String label,
                     IProject project) {
            this.name = name;
            this.label = label;
            this.project = project;
            this.listener = new TestRunListener() {

                @Override
                public void testCaseFinished(@Nullable ITestCaseElement element) {
                    if (element != null && Live.this.name.equals(element.getTestRunSession().getTestRunName())) {
                        Live.this.tests.add(testCase(element));
                    }
                }

                @Override
                public void sessionFinished(@Nullable ITestRunSession session) {
                    if (session != null && Live.this.name.equals(session.getTestRunName())) {
                        Live.this.tests.addAll(classFailures(session));
                        Live.this.finished.set(true);
                    }
                }
            };
        }

        /// What was run, such as `FooTest#testBar`.
        public String label() {
            return this.label;
        }

        public IProject project() {
            return this.project;
        }

        /// The launch of the run, absent until it started.
        public @Nullable ILaunch launch() {
            return this.launch;
        }

        /// The tests that finished so far.
        public Run snapshot() {
            ILaunch started = this.launch;
            if (started == null) {
                throw new IllegalStateException("The run has not started");
            }

            return new Run(new ArrayList<>(this.tests), this.finished.get(), started);
        }

        /// Whether no more results will come: JUnit reported the end, or the test VM ended a while ago.
        public boolean isOver() {
            if (this.finished.get()) {
                return true;
            }

            ILaunch started = this.launch;
            if (started == null || started.isTerminated() == false) {
                return false;
            }

            long now = System.nanoTime();
            if (this.exitedAt == 0) {
                this.exitedAt = now;
                return false;
            }

            return now - this.exitedAt > AFTER_EXIT_MILLIS * 1_000_000;
        }

        /// Stops collecting. The results so far stay readable.
        public void close() {
            JUnitCore.removeTestRunListener(this.listener);
            this.listening = false;
        }

        /// Whether the run still collects results from JUnit.
        public boolean isListening() {
            return this.listening;
        }
    }

    /// Starts a test run in a launch mode such as `debug` and returns at once.
    ///
    /// @param label what is run, for the results
    public static Live start(ILaunchConfigurationWorkingCopy configuration,
                             String mode,
                             String label,
                             IProject project,
                             IProgressMonitor monitor) throws CoreException {
        Live live = new Live(configuration.getName(), label, project);
        JUnitCore.addTestRunListener(live.listener);
        try {
            live.launch = configuration.launch(mode, monitor, false, true);
            return live;
        }
        catch (CoreException | RuntimeException e) {
            live.close();
            throw e;
        }
    }

    /// Waits until the run is over, `until` says so, or the monitor is cancelled, and returns the tests that finished
    /// so far.
    ///
    /// @param stopOnCancel whether a cancelled wait terminates the run
    public static Run await(Live live, IProgressMonitor monitor, BooleanSupplier until, boolean stopOnCancel) {
        ILaunch launch = live.snapshot().launch();
        while (live.isOver() == false && until.getAsBoolean() == false) {
            if (monitor.isCanceled()) {
                if (stopOnCancel) {
                    stop(launch);
                }
                break;
            }

            try {
                Thread.sleep(POLL_MILLIS);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (stopOnCancel) {
                    stop(launch);
                }
                break;
            }
        }

        return live.snapshot();
    }

    /// The failures JUnit reported on test classes themselves, such as an exception in `@BeforeAll`. Their tests never
    /// ran, so no test case reports them.
    static List<TestCase> classFailures(ITestElementContainer container) {
        List<TestCase> failures = new ArrayList<>();
        for (ITestElement child : container.getChildren()) {
            if (child instanceof ITestSuiteElement suite) {
                ITestElement.FailureTrace trace = suite.getFailureTrace();
                if (trace != null && trace.getTrace() != null) {
                    failures.add(new TestCase(suite.getSuiteTypeName(),
                                              CLASS_LEVEL,
                                              Outcome.ERROR,
                                              suite.getElapsedTimeInSeconds(),
                                              trimTrace(trace.getTrace())));
                }

                failures.addAll(classFailures(suite));
            }
        }

        return failures;
    }

    private static void stop(ILaunch launch) {
        try {
            launch.terminate();
        }
        catch (DebugException _) {
            // The run is reported as unfinished either way
        }
    }

    private static TestCase testCase(ITestCaseElement element) {
        Outcome outcome = outcome(element.getTestResult(false));
        String trace = "";
        if (element.getFailureTrace() != null && element.getFailureTrace().getTrace() != null) {
            trace = trimTrace(element.getFailureTrace().getTrace());
        }

        return new TestCase(element.getTestClassName(),
                            element.getTestMethodName(),
                            outcome,
                            element.getElapsedTimeInSeconds(),
                            trace);
    }

    private static Outcome outcome(ITestElement.Result result) {
        if (result == ITestElement.Result.FAILURE) {
            return Outcome.FAILED;
        }

        if (result == ITestElement.Result.ERROR) {
            return Outcome.ERROR;
        }

        if (result == ITestElement.Result.IGNORED) {
            return Outcome.SKIPPED;
        }

        return Outcome.PASSED;
    }

    private static boolean isNoise(String frame) {
        return NOISE.stream().anyMatch(frame::startsWith);
    }

    /// The trace without the frames of JUnit, the test runner and reflection, cut at a fixed number of lines.
    static String trimTrace(String trace) {
        List<String> kept = new ArrayList<>();
        int dropped = 0;
        for (String line : trace.split("\\R")) {
            String frame = line.strip();
            if (line.isBlank() || isNoise(frame)) {
                continue;
            }

            if (kept.size() < MAX_TRACE_LINES) {
                kept.add(line.stripTrailing());
            }
            else {
                dropped++;
            }
        }

        if (dropped > 0) {
            kept.add("\t... %d more lines".formatted(dropped));
        }

        return String.join("\n", kept);
    }

    private JUnitRuns() {
        // Static functions only
    }
}
