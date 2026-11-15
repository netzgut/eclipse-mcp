package net.netzgut.eclipse.mcp.internal.eclipse;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.launching.JavaLaunchDelegate;
import org.eclipse.jdt.launching.JavaRuntime;
import org.jspecify.annotations.NullMarked;

/// JDT's own check for compile errors before a launch, reached through its delegate.
///
/// The projects are the configuration's project and every project it requires, transitively, in
/// build order. A problem is what JDT's launch counts as one. When the check finds one, Eclipse asks
/// the user in a dialog whether to launch anyway, which would hold the call. So the tool refuses
/// first, with the same verdict.
@NullMarked
final class LaunchCheck extends JavaLaunchDelegate {

    /// The projects JDT would report as having errors before launching the configuration.
    List<IProject> projectsWithErrors(ILaunchConfiguration configuration) throws CoreException {
        List<IProject> withErrors = new ArrayList<>();
        IJavaProject javaProject = JavaRuntime.getJavaProject(configuration);
        if (javaProject == null) {
            return withErrors;
        }

        // As JDT's preLaunchCheck orders them; getProjectsForProblemSearch is only filled during a launch
        for (IProject project : computeReferencedBuildOrder(new IProject[] { javaProject.getProject() })) {
            if (existsProblems(project)) {
                withErrors.add(project);
            }
        }

        return withErrors;
    }
}
