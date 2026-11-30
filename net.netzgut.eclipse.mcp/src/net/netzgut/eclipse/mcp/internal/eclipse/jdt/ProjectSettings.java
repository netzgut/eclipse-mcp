package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import java.util.List;
import java.util.Locale;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// The settings of a Java project that decide how its code must be written.
///
/// @param project the project name
/// @param filesWithOwnEncoding the number of files and folders whose encoding differs from the project's
/// @param jre the JRE the project compiles against
/// @param raisedToError the compiler problems set to `error` whose JDT default is milder
@NullMarked
public record ProjectSettings(String project,
                              Value compliance,
                              Value source,
                              Value target,
                              Value release,
                              Value preview,
                              Jre jre,
                              Value encoding,
                              int filesWithOwnEncoding,
                              NullAnalysis nullAnalysis,
                              AnnotationProcessing annotationProcessing,
                              List<Value> raisedToError) {

    public ProjectSettings {
        raisedToError = List.copyOf(raisedToError);
    }

    /// Where a value is set.
    public enum Origin {
        /// In the project's own settings.
        PROJECT,
        /// In the workspace preferences, or the default.
        WORKSPACE;

        public String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /// One value and where it is set.
    public record Value(String value, Origin origin) {
    }

    /// The JRE a project compiles against.
    ///
    /// @param container the path of the JRE container entry, absent without one
    /// @param name the name of the installed JRE, absent when none resolves
    /// @param location the install location, absent when none resolves
    /// @param version the Java version of the installed JRE, absent when unknown
    public record Jre(@Nullable String container,
                      @Nullable String name,
                      @Nullable String location,
                      @Nullable String version) {
    }

    /// Annotation-based null analysis.
    public record NullAnalysis(Value enabled,
                               Value nonNull,
                               Value nullable,
                               Value nonNullByDefault,
                               Value secondaryNonNull,
                               Value secondaryNullable,
                               Value secondaryNonNullByDefault) {
    }

    /// Annotation processing during the build.
    public record AnnotationProcessing(Value enabled, Value generatedSources, Value generatedTestSources) {
    }
}
