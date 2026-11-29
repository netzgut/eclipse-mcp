package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.internal.corext.refactoring.code.ExtractConstantRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.ExtractMethodRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.ExtractTempRefactoring;
import org.eclipse.jdt.internal.corext.util.JdtFlags;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.jspecify.annotations.NullMarked;

/// Eclipse's extract refactorings, built from JDT's internal classes. Each takes the code as offset and length in the
/// unit's source.
///
/// Their initial checks reset some options, such as replacing every occurrence of a literal, so the options are set
/// after that check.
@NullMarked
public final class Extractions {

    private Extractions() {
        // Static functions only
    }

    /// Extracts statements or an expression into a new method of the enclosing type.
    ///
    /// @param replaceAll also replaces the duplicates of the code in the same type
    public static Refactoring method(ICompilationUnit unit, //
                                     int offset,
                                     int length,
                                     String name,
                                     Visibility visibility,
                                     boolean replaceAll) {
        return new ConfiguredAfterInitialCheck<>(new ExtractMethodRefactoring(unit, offset, length), extraction -> {
            extraction.setMethodName(name);
            extraction.setVisibility(visibility.modifier());
            extraction.setReplaceDuplicates(replaceAll);
        });
    }

    /// Extracts an expression into a new local variable.
    ///
    /// @param replaceAll also replaces the other occurrences of the expression in the same method
    public static Refactoring variable(ICompilationUnit unit, //
                                       int offset,
                                       int length,
                                       String name,
                                       boolean replaceAll) {
        return new ConfiguredAfterInitialCheck<>(new ExtractTempRefactoring(unit, offset, length), extraction -> {
            extraction.setTempName(name);
            extraction.setReplaceAllOccurrences(replaceAll);
            extraction.setReplaceAllOccurrencesInThisFile(false);
        });
    }

    /// Extracts a constant expression into a new `static final` field of the enclosing type. In an interface the
    /// constant is public, whatever `visibility` says.
    ///
    /// @param replaceAll also replaces the other occurrences of the expression in the same type
    public static Refactoring constant(ICompilationUnit unit, //
                                       int offset,
                                       int length,
                                       String name,
                                       Visibility visibility,
                                       boolean replaceAll) {
        return new ConfiguredAfterInitialCheck<>(new ExtractConstantRefactoring(unit, offset, length), extraction -> {
            extraction.setConstantName(name);
            extraction.setReplaceAllOccurrences(replaceAll);
            if (extraction.getTargetIsInterface() == false) {
                extraction.setVisibility(flag(visibility));
            }
        });
    }

    /// The visibility as the string constant of [JdtFlags] that [ExtractConstantRefactoring] compares by identity.
    private static String flag(Visibility visibility) {
        return switch (visibility) {
            case PUBLIC -> JdtFlags.VISIBILITY_STRING_PUBLIC;
            case PROTECTED -> JdtFlags.VISIBILITY_STRING_PROTECTED;
            case PACKAGE -> JdtFlags.VISIBILITY_STRING_PACKAGE;
            case PRIVATE -> JdtFlags.VISIBILITY_STRING_PRIVATE;
        };
    }
}
