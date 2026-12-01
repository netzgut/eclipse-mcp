package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.eclipse.core.resources.ProjectScope;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.preferences.DefaultScope;
import org.eclipse.core.runtime.preferences.IScopeContext;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.internal.corext.fix.CleanUpConstants;
import org.eclipse.jdt.internal.corext.fix.CleanUpPreferenceUtil;
import org.eclipse.jdt.internal.corext.fix.CleanUpRefactoring;
import org.eclipse.jdt.internal.ui.JavaPlugin;
import org.eclipse.jdt.internal.ui.fix.MapCleanUpOptions;
import org.eclipse.jdt.internal.ui.preferences.formatter.ProfileManager.Profile;
import org.eclipse.jdt.ui.JavaUI;
import org.eclipse.jdt.ui.cleanup.ICleanUp;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.eclipse.ltk.core.refactoring.TextEditBasedChange;
import org.eclipse.ltk.core.refactoring.TextEditBasedChangeGroup;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Eclipse's Clean Up on compilation units: the project's profile, or another one by name, as Source > Clean Up runs
/// it.
///
/// Uses JDT's internal `CleanUpRefactoring`, `CleanUpPreferenceUtil` and the clean-up registry of `JavaPlugin`.
@NullMarked
public final class CleanUps {

    private CleanUps() {
        // Static functions only
    }

    /// The names of the profiles the workspace knows, its own and the built-in ones, and those the projects keep in
    /// their own settings.
    public static List<String> profileNames(List<IJavaProject> projects) {
        Set<String> names = new LinkedHashSet<>();
        CleanUpPreferenceUtil.loadProfiles(InstanceScope.INSTANCE).forEach(profile -> names.add(profile.getName()));
        for (IJavaProject project : projects) {
            @Nullable String own = ownProfile(project);
            if (own != null) {
                names.add(own);
            }
        }

        return List.copyOf(names);
    }

    /// The settings of the profile named `name`, from the workspace or else from the settings of a project that keeps
    /// it; absent when none knows a profile of that name.
    public static @Nullable Map<String, String> profile(String name, //
                                                        List<IJavaProject> projects) {
        for (Profile profile : CleanUpPreferenceUtil.loadProfiles(InstanceScope.INSTANCE)) {
            if (profile.getName().equals(name)) {
                return profile.getSettings();
            }
        }

        for (IJavaProject project : projects) {
            if (name.equals(ownProfile(project))) {
                return CleanUpPreferenceUtil.loadOptions(new ProjectScope(project.getProject()));
            }
        }

        return null;
    }

    /// The name of the profile a project keeps in its own settings; absent when it uses one of the workspace.
    private static @Nullable String ownProfile(IJavaProject project) {
        @Nullable String id = id(new ProjectScope(project.getProject()));
        return id != null && id.startsWith("_") ? id.substring(1) : null;
    }

    /// The name of the profile `project` uses, from its own settings or the workspace's.
    public static String profileName(IJavaProject project) {
        @Nullable String own = id(new ProjectScope(project.getProject()));
        @Nullable String chosen = own == null ? id(InstanceScope.INSTANCE) : own;
        String id = chosen != null ? chosen
            : DefaultScope.INSTANCE.getNode(JavaUI.ID_PLUGIN).get(CleanUpConstants.CLEANUP_PROFILE,
                                                                  CleanUpConstants.DEFAULT_PROFILE);

        for (Profile profile : CleanUpPreferenceUtil.loadProfiles(InstanceScope.INSTANCE)) {
            if (profile.getID().equals(id)) {
                return profile.getName();
            }
        }

        // A profile kept in the project's settings only is stored under its name with a leading underscore
        return id.startsWith("_") ? id.substring(1) : id;
    }

    /// The Clean Up of `units`: with each project's own profile when `settings` is absent, with `settings` otherwise.
    public static Run refactoring(List<ICompilationUnit> units, //
                                  @Nullable Map<String, String> settings) {
        Run run = new Run();
        for (ICompilationUnit unit : units) {
            run.addCompilationUnit(unit);
        }

        run.setUseOptionsFromProfile(settings == null);
        MapCleanUpOptions options = settings == null ? null : new MapCleanUpOptions(settings);
        for (ICleanUp cleanUp : JavaPlugin.getDefault().getCleanUpRegistry().createCleanUps()) {
            if (options != null) {
                cleanUp.setOptions(options);
            }
            run.addCleanUp(cleanUp);
        }

        return run;
    }

    /// The Clean Up, and after its final check, which clean-ups change how many files.
    public static final class Run extends CleanUpRefactoring {

        private final Map<String, Integer> files = new TreeMap<>();

        private Run() {
            super("Clean Up");
        }

        /// Each clean-up that changes something, as Eclipse describes it, with the number of files it changes.
        public Map<String, Integer> files() {
            return Collections.unmodifiableMap(new TreeMap<>(this.files));
        }

        @Override
        public RefactoringStatus checkFinalConditions(@Nullable IProgressMonitor monitor) throws CoreException,
                                                                                         OperationCanceledException {
            RefactoringStatus status = super.checkFinalConditions(monitor);
            this.files.clear();
            if (status.hasFatalError() == false) {
                count(createChange(null), this.files);
            }

            return status;
        }
    }

    private static void count(Change change, //
                              Map<String, Integer> files) {
        if (change instanceof CompositeChange composite) {
            for (Change child : composite.getChildren()) {
                count(child, files);
            }
            return;
        }

        Set<String> names = new LinkedHashSet<>();
        if (change instanceof TextEditBasedChange text) {
            for (TextEditBasedChangeGroup group : text.getChangeGroups()) {
                names.add(group.getName());
            }
        }

        if (names.isEmpty()) {
            names.add(change.getName());
        }

        for (String name : names) {
            files.merge(name, 1, Integer::sum);
        }
    }

    private static @Nullable String id(IScopeContext scope) {
        return scope.getNode(JavaUI.ID_PLUGIN).get(CleanUpConstants.CLEANUP_PROFILE, null);
    }
}
