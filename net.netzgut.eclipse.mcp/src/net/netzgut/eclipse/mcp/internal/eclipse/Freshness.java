package net.netzgut.eclipse.mcp.internal.eclipse;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jdt.core.JavaCore;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.CallTimings;

/// Brings the workspace up to date with the disk before a tool reads code state.
///
/// The agent edits files on disk, outside Eclipse. [#ensure] refreshes the touched resources and then waits for the
/// auto-build, so problems and compiled classes match the files. A project is refreshed only where it holds code, see
/// [Reach#CODE], unless the caller asks for everything. With "Build Automatically" off it builds the affected projects
/// itself and says so; the setting stays off. It builds only when the caller allows it: a build runs project code, so
/// only the build and test tier may.
///
/// Call it outside every job: waiting for the build from inside a job that holds a rule can deadlock.
@NullMarked
public final class Freshness {

    /// The note when "Build Automatically" is off and the call may not build.
    public static final String NOT_BUILT = "Build Automatically is off in Eclipse, and the build and test tier is "
                                           + "off, so nothing was built. Problems and compiled classes may be "
                                           + "stale.";

    /// Whether a call may build when "Build Automatically" is off.
    public enum Build {

        /// The build and test tier is on.
        ALLOWED,

        /// The build and test tier is off. The call refreshes only.
        NOT_ALLOWED
    }

    /// How far the refresh of a project reaches.
    public enum Reach {

        /// The folders that hold code: every top-level folder except derived ones, such as build output, the caches
        /// `.git` and `.gradle`, and folders that are other projects, which are refreshed as projects of their own.
        CODE,

        /// Everything on disk, for an explicit refresh such as after a git checkout.
        EVERYTHING
    }

    /// The note when a build held the workspace, so nothing was refreshed or built for this call.
    public static final String BUSY = "Eclipse is building, so the files were not refreshed for this call. "
                                      + "Results may change when the build ends; call again then.";

    /// How long a read waits for a rule a build holds before it goes on without refreshing.
    private static final Duration BUSY_WAIT = Duration.ofMillis(200L);

    /// Top-level folders of tools that never hold code, even where they are not marked derived.
    private static final Set<String> CACHES = Set.of(".git", ".gradle");

    /// How often the wait for the auto-build checks for one that was scheduled again.
    private static final long AUTO_BUILD_POLL_MILLIS = 20L;

    /// Refreshes the resources and waits for, or runs, the build.
    ///
    /// @return notes for the result, such as which projects were built; empty when the auto-build ran
    public static List<String> ensure(Collection<IResource> resources,
                                      Build build,
                                      IProgressMonitor monitor) throws CoreException {
        return ensure(resources, Reach.CODE, build, monitor);
    }

    /// Refreshes the resources as far as `reach` says and waits for, or runs, the build.
    ///
    /// @return notes for the result, such as which projects were built; empty when the auto-build ran
    public static List<String> ensure(Collection<IResource> resources,
                                      Reach reach,
                                      Build build,
                                      IProgressMonitor monitor) throws CoreException {
        try (ChangeLog changes = ChangeLog.record(ResourcesPlugin.getWorkspace())) {
            return ensure(resources, reach, build, monitor, changes);
        }
    }

    private static List<String> ensure(Collection<IResource> resources,
                                       Reach reach,
                                       Build build,
                                       IProgressMonitor monitor,
                                       ChangeLog changes) throws CoreException {
        long start = System.nanoTime();
        Set<IProject> projects = new LinkedHashSet<>();
        boolean refreshed = true;

        for (IResource resource : resources) {
            refreshed &= whenFree(refreshRule(resource), //
                                  monitor,
                                  () -> refresh(resource, reach, monitor));
            IProject project = resource.getProject();
            if (project != null && project.isOpen()) {
                projects.add(project);
            }
        }

        // A change on disk in a project these depend on changes their problems and classes too
        Set<IProject> required = required(projects);
        required.removeAll(projects);
        for (IProject project : required) {
            refreshed &= whenFree(refreshRule(project), monitor, () -> refresh(project, reach, monitor));
        }

        CallTimings.add(CallTimings.REFRESH, System.nanoTime() - start);
        if (refreshed == false) {
            return List.of(BUSY);
        }

        projects.addAll(required);

        changes.phase("build");

        long building = System.nanoTime();
        try {
            return build(projects, build, monitor);
        }
        finally {
            CallTimings.add(CallTimings.BUILD, System.nanoTime() - building);
        }
    }

    /// The note when the build after a change could not run, so its compile errors were not collected.
    public static final String NOT_CHECKED = "Eclipse was building, so the compile errors after the change were not "
                                             + "collected. Call get_problems on the changed files once the build ends.";

    /// Waits for, or runs, the build after a change this server made through the workspace, such as a refactoring.
    /// Nothing is refreshed: the workspace already knows the change. The projects that depend on the changed ones are
    /// built too.
    ///
    /// @return notes for the result: [#NOT_CHECKED] when a build held the workspace, [#NOT_BUILT] when nothing was
    ///         built, else which projects were built, or empty when the auto-build ran
    public static List<String> afterChange(Collection<IResource> resources, //
                                           Build build,
                                           IProgressMonitor monitor) throws CoreException {
        Set<IProject> projects = new LinkedHashSet<>();
        for (IResource resource : resources) {
            IProject project = resource.getProject();
            if (project != null && project.isOpen()) {
                projects.add(project);
            }
        }

        projects.addAll(required(projects));
        projects.addAll(dependents(projects));
        return build(projects, build, monitor).stream() //
                                              .map(note -> BUSY.equals(note) ? NOT_CHECKED : note)
                                              .toList();
    }

    /// Every open project that requires one of the given ones, transitively.
    private static Set<IProject> dependents(Set<IProject> projects) throws CoreException {
        Set<IProject> dependents = new LinkedHashSet<>();
        for (IProject candidate : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
            if (candidate.isOpen() && projects.contains(candidate) == false) {
                Set<IProject> requires = required(List.of(candidate));
                if (requires.stream().anyMatch(projects::contains)) {
                    dependents.add(candidate);
                }
            }
        }

        return dependents;
    }

    /// Refreshes only `resource`, for a call that reads its text alone, such as an outline. The projects it requires
    /// and the build cannot change that text, so neither is refreshed nor waited for.
    ///
    /// @return [#BUSY] when a build held the project, else empty
    public static List<String> ensureText(IResource resource, //
                                          IProgressMonitor monitor) throws CoreException {
        long start = System.nanoTime();
        try {
            if (whenFree(refreshRule(resource), //
                         monitor,
                         () -> refresh(resource, monitor))) {
                return List.of();
            }

            return List.of(BUSY);
        }
        finally {
            CallTimings.add(CallTimings.REFRESH, System.nanoTime() - start);
        }
    }

    /// Refreshes every open project, for a call that reads the whole workspace.
    public static List<String> ensureWorkspace(Build build, //
                                               IProgressMonitor monitor) throws CoreException {
        return ensureWorkspace(Reach.CODE, build, monitor);
    }

    /// Refreshes every open project as far as `reach` says.
    public static List<String> ensureWorkspace(Reach reach,
                                               Build build,
                                               IProgressMonitor monitor) throws CoreException {
        List<IResource> projects = new ArrayList<>();
        for (IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
            if (project.isOpen()) {
                projects.add(project);
            }
        }

        return ensure(projects, reach, build, monitor);
    }

    /// Every open project the given ones require, transitively: project references and Java build path entries.
    static Set<IProject> required(Collection<IProject> projects) throws CoreException {
        Set<IProject> found = new LinkedHashSet<>();
        Deque<IProject> pending = new ArrayDeque<>(projects);
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();

        while (pending.isEmpty() == false) {
            IProject project = pending.removeFirst();
            List<IProject> direct = new ArrayList<>(List.of(project.getReferencedProjects()));
            if (project.hasNature(JavaCore.NATURE_ID)) {
                for (String name : JavaCore.create(project).getRequiredProjectNames()) {
                    direct.add(root.getProject(name));
                }
            }

            for (IProject next : direct) {
                if (next.isOpen() && found.add(next)) {
                    pending.addLast(next);
                }
            }
        }

        return found;
    }

    /// The rule a refresh of `resource` needs, taken on its project so a missing file's parent is covered too.
    private static @Nullable ISchedulingRule refreshRule(IResource resource) {
        IResource scope = resource;
        IProject project = resource.getProject();
        if (project != null) {
            scope = project;
        }

        return ResourcesPlugin.getWorkspace() //
                              .getRuleFactory() //
                              .refreshRule(scope);
    }

    /// Workspace work that may throw.
    @FunctionalInterface
    private interface Work {

        void run() throws CoreException;
    }

    /// Runs `work` holding `rule`, unless another job holds a conflicting rule, such as a running build. Then it waits
    /// only [#BUSY_WAIT] and does nothing: a read must not wait for a build.
    ///
    /// @return whether the work ran
    static boolean whenFree(@Nullable ISchedulingRule rule, //
                            IProgressMonitor monitor,
                            Work work) throws CoreException {
        IJobManager jobs = Job.getJobManager();
        ShortWait waiting = new ShortWait(monitor);
        try {
            jobs.beginRule(rule, waiting);
            work.run();
            return true;
        }
        catch (OperationCanceledException e) {
            if (waiting.expired && monitor.isCanceled() == false) {
                return false;
            }

            throw e;
        }
        finally {
            // Required even when beginRule failed
            jobs.endRule(rule);
        }
    }

    /// A monitor that counts as cancelled after [#BUSY_WAIT], or when the call's monitor is.
    private static final class ShortWait extends NullProgressMonitor {

        private final IProgressMonitor call;
        private final long             endNanos = System.nanoTime() + BUSY_WAIT.toNanos();
        private volatile boolean       expired;

        ShortWait(IProgressMonitor call) {
            this.call = call;
        }

        @Override
        public boolean isCanceled() {
            if (System.nanoTime() - this.endNanos > 0) {
                this.expired = true;
            }

            return this.expired || this.call.isCanceled();
        }
    }

    /// A project is refreshed as far as `reach` says; any other resource completely.
    private static void refresh(IResource resource, //
                                Reach reach,
                                IProgressMonitor monitor) throws CoreException {
        if (reach == Reach.CODE && resource instanceof IProject project) {
            refreshCode(project, monitor);
        }
        else {
            refresh(resource, monitor);
        }
    }

    /// Refreshes the project's root, then each top-level folder that [#holdsCode].
    private static void refreshCode(IProject project, //
                                    IProgressMonitor monitor) throws CoreException {
        project.refreshLocal(IResource.DEPTH_ONE, monitor);
        Set<IPath> projects = new HashSet<>();
        for (IProject other : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
            IPath location = other.getLocation();
            if (other.equals(project) == false && location != null) {
                projects.add(location);
            }
        }

        for (IResource member : project.members()) {
            if (member instanceof IFolder folder && holdsCode(folder, projects)) {
                folder.refreshLocal(IResource.DEPTH_INFINITE, monitor);
            }
        }
    }

    /// Whether a top-level folder can hold code: it is not derived, not a cache, and not another project.
    static boolean holdsCode(IFolder folder, //
                             Set<IPath> projectLocations) {
        if (folder.isDerived() || CACHES.contains(folder.getName())) {
            return false;
        }

        IPath location = folder.getLocation();
        return location == null || projectLocations.contains(location) == false;
    }

    /// A resource the workspace does not know yet is found by refreshing its parent.
    private static void refresh(IResource resource, //
                                IProgressMonitor monitor) throws CoreException {
        if (resource.exists() == false) {
            IContainer parent = resource.getParent();
            if (parent != null) {
                parent.refreshLocal(IResource.DEPTH_ONE, monitor);
            }
        }

        int depth = IResource.DEPTH_ZERO;
        if (resource instanceof IContainer) {
            depth = IResource.DEPTH_INFINITE;
        }

        resource.refreshLocal(depth, monitor);
    }

    /// Waits until no auto-build is pending, and starts each one that sleeps.
    ///
    /// Every workspace operation, even one that changed nothing, schedules the auto-build after a delay of 100 to 500
    /// ms, and an operation of another thread can schedule it again. Joining the family would sit out each delay; an
    /// auto-build with nothing to do ends at once.
    private static void awaitAutoBuild(IProgressMonitor monitor) throws InterruptedException {
        IJobManager jobs = Job.getJobManager();
        Job[] pending = jobs.find(ResourcesPlugin.FAMILY_AUTO_BUILD);
        while (pending.length > 0) {
            for (Job job : pending) {
                job.wakeUp();
                job.join(AUTO_BUILD_POLL_MILLIS, monitor);
            }

            pending = jobs.find(ResourcesPlugin.FAMILY_AUTO_BUILD);
        }
    }

    private static List<String> build(Set<IProject> projects,
                                      Build build,
                                      IProgressMonitor monitor) throws CoreException {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        if (workspace.isAutoBuilding()) {
            try {
                awaitAutoBuild(monitor);
            }
            catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                throw new OperationCanceledException();
            }

            return List.of();
        }

        if (projects.isEmpty()) {
            return List.of();
        }

        if (build == Build.NOT_ALLOWED) {
            return List.of(NOT_BUILT);
        }

        // Required projects first, so a dependent sees their classes
        IProject[] ordered = workspace.computeProjectOrder(projects.toArray(IProject[]::new)).projects;
        boolean built = whenFree(workspace.getRuleFactory().buildRule(), monitor, () -> {
            for (IProject project : ordered) {
                project.build(IncrementalProjectBuilder.INCREMENTAL_BUILD, monitor);
            }
        });

        if (built == false) {
            return List.of(BUSY);
        }

        String names = projects.stream().map(IProject::getName).collect(Collectors.joining(", "));
        return List.of("Build Automatically is off in Eclipse, so these projects were built for this call: "
                       + names
                       + ".");
    }

    private Freshness() {
        // Static functions only
    }
}
