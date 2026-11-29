package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Decides whether a request may run, before a tool runs or a resource is read. Lists are not asked.
///
/// It may block while it decides, such as while it waits for the user. It runs on the request's thread.
@NullMarked
@FunctionalInterface
public interface Admission {

    /// Lets every request run.
    Admission OPEN = (_, _, _) -> null;

    /// Why the request may not run. Absent when it may.
    ///
    /// @param target the name of the tool, or the URI of the resource
    @Nullable String refusal(Caller caller, //
                             String target,
                             CallContext context);
}
