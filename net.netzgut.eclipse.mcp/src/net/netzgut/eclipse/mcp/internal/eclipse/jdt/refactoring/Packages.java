package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.internal.corext.refactoring.changes.CreatePackageChange;
import org.eclipse.ltk.core.refactoring.Change;
import org.jspecify.annotations.NullMarked;

/// Eclipse's change that creates a package, from JDT's internal classes, so the creation is a step of its own on the
/// undo stack.
@NullMarked
public final class Packages {

    private Packages() {
        // Static functions only
    }

    /// The change that creates the package's folder.
    public static Change create(IPackageFragment fragment) {
        return new CreatePackageChange(fragment);
    }
}
