package net.netzgut.eclipse.mcp.internal.eclipse;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// Checks before a launch and stopping a launch.
@NullMarked
public final class Launches {

    /// How long [#terminate] waits for the processes to end.
    public static final Duration TERMINATE_WAIT = Duration.ofSeconds(10);

    private static final int  LISTED_ERRORS = 5;
    private static final long POLL_MILLIS   = 50;

    /// Fails when JDT's launch check finds compile errors in the configuration's project or a
    /// project it requires, transitively.
    ///
    /// Eclipse would otherwise ask the user in a dialog whether to launch anyway, and the call would
    /// hang on it.
    ///
    /// @throws ToolFailure naming the projects and listing their first errors
    public static void requireNoErrors(ILaunchConfiguration configuration, //
                                       PathContext paths) throws ToolFailure, CoreException {
        List<IProject> projects = new LaunchCheck().projectsWithErrors(configuration);
        if (projects.isEmpty()) {
            return;
        }

        List<Problems.Problem> errors = new ArrayList<>();
        for (IProject project : projects) {
            errors.addAll(Problems.collect(project, IMarker.SEVERITY_ERROR, paths));
        }

        String names = projects.stream().map(IResource::getName).collect(Collectors.joining(", "));
        String listed = errors.stream().limit(LISTED_ERRORS).map(Problems::line).collect(Collectors.joining("\n"));

        throw new ToolFailure("%s has compile errors, so Eclipse would not launch %s. Fix them first; get_problems ".formatted(names,
                                                                                                                               configuration.getName())
                              + "lists them all.\n"
                              + listed);
    }

    /// Asks the launch to stop and waits up to [#TERMINATE_WAIT] for it to end.
    ///
    /// @return whether it ended in time
    public static boolean terminate(ILaunch launch) throws DebugException {
        if (launch.isTerminated()) {
            return true;
        }

        launch.terminate();

        long deadline = System.nanoTime() + TERMINATE_WAIT.toNanos();
        while (launch.isTerminated() == false && System.nanoTime() < deadline) {
            try {
                Thread.sleep(POLL_MILLIS);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return launch.isTerminated();
            }
        }

        return launch.isTerminated();
    }

    private Launches() {
        // Static functions only
    }
}
