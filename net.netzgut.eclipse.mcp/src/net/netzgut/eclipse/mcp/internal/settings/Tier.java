package net.netzgut.eclipse.mcp.internal.settings;

import org.jspecify.annotations.NullMarked;

/// A permission tier. A tool belongs to exactly one; a disabled tier's tools are not listed.
@NullMarked
public enum Tier {

    /// Observes the workspace without changing a file.
    READ,

    /// Changes source files or the user's editors.
    EDIT,

    /// Builds, Gradle synchronization and test runs. Runs any code the agent wrote, on the host.
    BUILD,

    /// Starts and stops launch configurations on the allowlist.
    LAUNCH,

    /// Sets breakpoints, reads and controls debug launches, and evaluates expressions. An evaluation runs code in the
    /// debugged program.
    DEBUG
}
