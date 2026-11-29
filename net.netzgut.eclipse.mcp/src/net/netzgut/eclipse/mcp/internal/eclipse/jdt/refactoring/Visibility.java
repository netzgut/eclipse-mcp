package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import org.eclipse.jdt.core.dom.Modifier;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// The visibility of a member a refactoring creates or changes.
@NullMarked
public enum Visibility {

    PUBLIC("public", Modifier.PUBLIC),
    PROTECTED("protected", Modifier.PROTECTED),
    PACKAGE("package", Modifier.NONE),
    PRIVATE("private", Modifier.PRIVATE);

    private final String keyword;
    private final int    modifier;

    Visibility(String keyword, //
               int modifier) {
        this.keyword = keyword;
        this.modifier = modifier;
    }

    /// The visibility named `public`, `protected`, `package` or `private`, or `null` for any other name.
    public static @Nullable Visibility named(@Nullable String keyword) {
        for (Visibility visibility : values()) {
            if (visibility.keyword.equals(keyword)) {
                return visibility;
            }
        }

        return null;
    }

    /// The flag of [Modifier] the refactorings take.
    int modifier() {
        return this.modifier;
    }
}
