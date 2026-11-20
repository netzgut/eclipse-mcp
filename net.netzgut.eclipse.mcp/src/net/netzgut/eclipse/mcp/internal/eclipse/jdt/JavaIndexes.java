package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.TypeNameRequestor;
import org.jspecify.annotations.NullMarked;

/// Waits for JDT's search indexes.
///
/// Quick fixes and Organize Imports look up types without waiting. Right after a project or a JDK was added, they miss
/// every type that is not indexed yet, such as `java.util.ArrayList`.
@NullMarked
public final class JavaIndexes {

    private static final char[] NO_TYPE = "$McpWaitForIndexes$".toCharArray();

    private JavaIndexes() {
        // Static functions only
    }

    /// Returns once the indexes are up to date: a search that waits for them and matches nothing.
    public static void waitUntilReady(IProgressMonitor monitor) throws JavaModelException {
        new SearchEngine().searchAllTypeNames(null,
                                              SearchPattern.R_EXACT_MATCH,
                                              NO_TYPE,
                                              SearchPattern.R_EXACT_MATCH | SearchPattern.R_CASE_SENSITIVE,
                                              IJavaSearchConstants.TYPE,
                                              SearchEngine.createWorkspaceScope(),
                                              new TypeNameRequestor() {
                                                  // Nothing matches
                                              },
                                              IJavaSearchConstants.WAIT_UNTIL_READY_TO_SEARCH,
                                              monitor);
    }
}
