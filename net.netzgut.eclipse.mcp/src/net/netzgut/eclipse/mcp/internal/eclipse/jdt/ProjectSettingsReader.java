package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ProjectScope;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.IVMInstall;
import org.eclipse.jdt.launching.IVMInstall2;
import org.eclipse.jdt.launching.JavaRuntime;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.osgi.service.prefs.BackingStoreException;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.ProjectSettings.Origin;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.ProjectSettings.Value;

/// Reads the [ProjectSettings] of a Java project.
///
/// The settings of annotation processing are read from the preferences of `org.eclipse.jdt.apt.core`, so this plug-in
/// does not depend on it.
@NullMarked
public final class ProjectSettingsReader {

    private static final String RESOURCES_NODE = "org.eclipse.core.resources";
    private static final String ENCODING_NODE  = "encoding";
    private static final String PROJECT_KEY    = "<project>";

    /// JDT's switch for annotation processing during the build. `JavaCore` has no constant for it.
    private static final String PROCESS_ANNOTATIONS = "org.eclipse.jdt.core.compiler.processAnnotations";

    private static final String APT_NODE                 = "org.eclipse.jdt.apt.core";
    private static final String APT_GEN_SRC_DIR          = "org.eclipse.jdt.apt.genSrcDir";
    private static final String APT_GEN_TEST_SRC_DIR     = "org.eclipse.jdt.apt.genTestSrcDir";
    private static final String DEFAULT_GEN_SRC_DIR      = ".apt_generated";
    private static final String DEFAULT_GEN_TEST_SRC_DIR = ".apt_generated_tests";

    private ProjectSettingsReader() {
    }

    /// The settings of `javaProject`.
    public static ProjectSettings read(IJavaProject javaProject) throws CoreException {
        IProject project = javaProject.getProject();
        Map<String, String> own = javaProject.getOptions(false);
        Map<String, String> effective = javaProject.getOptions(true);

        List<Value> raised = CompilerOptions.raisedToError(effective, JavaCore.getDefaultOptions()) //
                                            .stream() //
                                            .map(key -> new Value(CompilerOptions.shortName(key), origin(own, key))) //
                                            .toList();

        return new ProjectSettings(project.getName(),
                                   option(javaProject, own, JavaCore.COMPILER_COMPLIANCE),
                                   option(javaProject, own, JavaCore.COMPILER_SOURCE),
                                   option(javaProject, own, JavaCore.COMPILER_CODEGEN_TARGET_PLATFORM),
                                   option(javaProject, own, JavaCore.COMPILER_RELEASE),
                                   option(javaProject, own, JavaCore.COMPILER_PB_ENABLE_PREVIEW_FEATURES),
                                   jre(javaProject),
                                   encoding(project),
                                   filesWithOwnEncoding(project),
                                   new ProjectSettings.NullAnalysis(option(javaProject,
                                                                           own,
                                                                           JavaCore.COMPILER_ANNOTATION_NULL_ANALYSIS),
                                                                    option(javaProject,
                                                                           own,
                                                                           JavaCore.COMPILER_NONNULL_ANNOTATION_NAME),
                                                                    option(javaProject,
                                                                           own,
                                                                           JavaCore.COMPILER_NULLABLE_ANNOTATION_NAME),
                                                                    option(javaProject,
                                                                           own,
                                                                           JavaCore.COMPILER_NONNULL_BY_DEFAULT_ANNOTATION_NAME),
                                                                    option(javaProject,
                                                                           own,
                                                                           JavaCore.COMPILER_NONNULL_ANNOTATION_SECONDARY_NAMES),
                                                                    option(javaProject,
                                                                           own,
                                                                           JavaCore.COMPILER_NULLABLE_ANNOTATION_SECONDARY_NAMES),
                                                                    option(javaProject,
                                                                           own,
                                                                           JavaCore.COMPILER_NONNULL_BY_DEFAULT_ANNOTATION_SECONDARY_NAMES)),
                                   new ProjectSettings.AnnotationProcessing(option(javaProject,
                                                                                   own,
                                                                                   PROCESS_ANNOTATIONS),
                                                                            apt(project, APT_GEN_SRC_DIR, DEFAULT_GEN_SRC_DIR),
                                                                            apt(project,
                                                                                APT_GEN_TEST_SRC_DIR,
                                                                                DEFAULT_GEN_TEST_SRC_DIR)),
                                   raised);
    }

    private static Value option(IJavaProject javaProject, //
                                Map<String, String> own,
                                String key) {
        String value = javaProject.getOption(key, true);
        return new Value(value == null ? "" : value, origin(own, key));
    }

    private static Origin origin(Map<String, String> own, //
                                 String key) {
        return own.containsKey(key) ? Origin.PROJECT : Origin.WORKSPACE;
    }

    private static ProjectSettings.Jre jre(IJavaProject javaProject) throws CoreException {
        @Nullable String container = Arrays.stream(javaProject.getRawClasspath()) //
                                 .filter(entry -> entry.getEntryKind() == IClasspathEntry.CPE_CONTAINER) //
                                 .map(entry -> entry.getPath()) //
                                 .filter(path -> JavaRuntime.JRE_CONTAINER.equals(path.segment(0))) //
                                 .map(Object::toString) //
                                 .findFirst() //
                                 .orElse(null);

        IVMInstall vm = JavaRuntime.getVMInstall(javaProject);
        if (vm == null) {
            return new ProjectSettings.Jre(container, null, null, null);
        }

        File location = vm.getInstallLocation();
        String version = vm instanceof IVMInstall2 versioned ? versioned.getJavaVersion() : null;
        return new ProjectSettings.Jre(container,
                                       vm.getName(),
                                       location == null ? null : location.getAbsolutePath(),
                                       version);
    }

    private static Value encoding(IProject project) throws CoreException {
        String own = project.getDefaultCharset(false);
        if (own != null) {
            return new Value(own, Origin.PROJECT);
        }

        return new Value(project.getDefaultCharset(true), Origin.WORKSPACE);
    }

    private static int filesWithOwnEncoding(IProject project) {
        IEclipsePreferences node = new ProjectScope(project).getNode(RESOURCES_NODE);
        try {
            if (node.nodeExists(ENCODING_NODE) == false) {
                return 0;
            }

            return (int) Arrays.stream(node.node(ENCODING_NODE).keys()) //
                               .filter(key -> PROJECT_KEY.equals(key) == false) //
                               .count();
        }
        catch (BackingStoreException _) {
            return 0;
        }
    }

    private static Value apt(IProject project, //
                             String key,
                             String fallback) {
        String own = new ProjectScope(project).getNode(APT_NODE).get(key, null);
        if (own != null) {
            return new Value(own, Origin.PROJECT);
        }

        @Nullable String workspace = InstanceScope.INSTANCE.getNode(APT_NODE).get(key, null);
        return new Value(workspace == null ? fallback : workspace, Origin.WORKSPACE);
    }
}
