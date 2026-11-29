package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.ILocalVariable;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.ISourceRange;
import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.internal.corext.refactoring.code.InlineConstantRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.InlineMethodRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.InlineTempRefactoring;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// Eclipse's inline refactorings, built from JDT's internal classes. Every use is inlined.
@NullMarked
public final class Inlinings {

    private Inlinings() {
        // Static functions only
    }

    /// Inlines a method at every call.
    ///
    /// @param keepDeclaration keeps the method after inlining
    public static Refactoring method(IMethod method, //
                                     boolean keepDeclaration) throws ToolFailure, CoreException {
        ITypeRoot root = method.getTypeRoot();
        ISourceRange name = method.getNameRange();
        if (root == null || name == null || name.getOffset() < 0) {
            throw new ToolFailure(method.getElementName() + " has no source to inline.");
        }

        InlineMethodRefactoring refactoring =
            InlineMethodRefactoring.create(root, parse(root), name.getOffset(), name.getLength());
        if (refactoring == null) {
            throw new ToolFailure("Eclipse cannot inline " + method.getElementName() + ".");
        }

        RefactoringStatus mode = refactoring.setCurrentMode(InlineMethodRefactoring.Mode.INLINE_ALL);
        if (mode.hasError()) {
            throw new ToolFailure("Eclipse cannot inline every call of %s: %s".formatted(method.getElementName(),
                                                                                       mode.getMessageMatchingSeverity(RefactoringStatus.ERROR)));
        }

        refactoring.setDeleteSource(keepDeclaration == false);
        return refactoring;
    }

    /// Inlines a local variable at every use. The declaration is always removed.
    public static Refactoring local(ILocalVariable local) throws ToolFailure {
        ISourceRange name = local.getNameRange();
        if (local.getTypeRoot() instanceof ICompilationUnit == false || name == null || name.getOffset() < 0) {
            throw new ToolFailure(local.getElementName() + " has no source to inline.");
        }

        return new InlineTempRefactoring((ICompilationUnit) local.getTypeRoot(), name.getOffset(), name.getLength());
    }

    /// Inlines a constant, a `static final` field with an initializer, at every use.
    ///
    /// @param keepDeclaration keeps the constant after inlining
    public static Refactoring constant(IField constant, //
                                       boolean keepDeclaration) throws ToolFailure, CoreException {
        ISourceRange name = constant.getNameRange();
        if (constant.getCompilationUnit() == null || name == null || name.getOffset() < 0) {
            throw new ToolFailure(constant.getElementName() + " has no source to inline.");
        }

        // Selecting the declaration, as the editor does; its options take effect only after the initial check
        ICompilationUnit unit = constant.getCompilationUnit();
        InlineConstantRefactoring refactoring =
            new InlineConstantRefactoring(unit, parse(unit), name.getOffset(), name.getLength());
        return new ConfiguredAfterInitialCheck<>(refactoring, configured -> {
            configured.setReplaceAllReferences(true);
            configured.setRemoveDeclaration(keepDeclaration == false);
        });
    }

    private static CompilationUnit parse(ITypeRoot root) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setSource(root);
        parser.setResolveBindings(true);
        return (CompilationUnit) parser.createAST(null);
    }
}
