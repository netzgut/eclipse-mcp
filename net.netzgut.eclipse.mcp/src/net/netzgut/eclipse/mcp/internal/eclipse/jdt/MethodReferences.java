package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.MethodReference;
import org.eclipse.jdt.core.dom.NodeFinder;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchMatch;
import org.eclipse.jdt.core.search.SearchParticipant;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.SearchRequestor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Finds the method references, such as `String::length`, whose target type is a given functional interface.
///
/// The search finds every method reference in the scope, and the AST of each file with one tells its target type. The
/// cost grows with the number of method references in the workspace, not with the matches.
@NullMarked
public final class MethodReferences {

    /// One method reference.
    ///
    /// @param unit the file it is in
    /// @param offset the offset of the expression in the file
    /// @param text the expression as written
    /// @param enclosing the member it is written in
    public record Found(ICompilationUnit unit, int offset, String text, IJavaElement enclosing) {
    }

    private MethodReferences() {
    }

    /// Collects the method references in `scope` into `matches`, the search half of [#targeting]. Separate, so a caller
    /// can stop it at a deadline and keep what it found.
    public static void search(IJavaSearchScope scope, //
                              List<SearchMatch> matches,
                              IProgressMonitor monitor) throws CoreException {
        SearchPattern pattern = SearchPattern.createPattern("*",
                                                            IJavaSearchConstants.METHOD,
                                                            IJavaSearchConstants.REFERENCES
                                                                                         | IJavaSearchConstants.METHOD_REFERENCE_EXPRESSION,
                                                            SearchPattern.R_PATTERN_MATCH);
        if (pattern == null) {
            return;
        }

        SearchRequestor requestor = new SearchRequestor() {

            @Override
            public void acceptSearchMatch(@Nullable SearchMatch match) {
                if (match != null) {
                    matches.add(match);
                }
            }
        };

        new SearchEngine().search(pattern,
                                  new SearchParticipant[] { SearchEngine.getDefaultSearchParticipant() },
                                  scope,
                                  requestor,
                                  monitor);
    }

    /// The matches of [#search] whose target type is `target` or a subtype of it.
    public static List<Found> targeting(IType target, //
                                        List<SearchMatch> matches,
                                        IProgressMonitor monitor) {
        Map<ICompilationUnit, List<SearchMatch>> byUnit = new LinkedHashMap<>();
        for (SearchMatch match : matches) {
            if (match.getElement() instanceof IJavaElement element
                && element.getAncestor(IJavaElement.COMPILATION_UNIT) instanceof ICompilationUnit unit) {
                byUnit.computeIfAbsent(unit, _ -> new ArrayList<>()).add(match);
            }
        }

        String name = target.getFullyQualifiedName('.');
        List<Found> found = new ArrayList<>();
        for (Map.Entry<ICompilationUnit, List<SearchMatch>> entry : byUnit.entrySet()) {
            if (monitor.isCanceled()) {
                break;
            }

            ICompilationUnit unit = entry.getKey();
            CompilationUnit ast = parse(unit, monitor);
            for (SearchMatch match : entry.getValue()) {
                MethodReference reference = referenceAt(ast, match.getOffset(), match.getLength());
                if (reference != null && targets(reference.resolveTypeBinding(), name)
                    && match.getElement() instanceof IJavaElement enclosing) {
                    found.add(new Found(unit, reference.getStartPosition(), reference.toString(), enclosing));
                }
            }
        }

        return found;
    }

    private static CompilationUnit parse(ICompilationUnit unit, //
                                         IProgressMonitor monitor) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setSource(unit);
        parser.setResolveBindings(true);
        return (CompilationUnit) parser.createAST(monitor);
    }

    /// The method reference that covers the match, absent when the node there is none.
    private static @Nullable MethodReference referenceAt(CompilationUnit ast, //
                                                         int offset,
                                                         int length) {
        ASTNode node = NodeFinder.perform(ast, offset, length);
        while (node != null && (node instanceof MethodReference) == false) {
            node = node.getParent();
        }

        return node instanceof MethodReference reference ? reference : null;
    }

    /// Whether `binding` is the type named `name`, or a subtype of it.
    private static boolean targets(@Nullable ITypeBinding binding, //
                                   String name) {
        if (binding == null) {
            return false;
        }

        ITypeBinding erasure = binding.getErasure();
        if (name.equals(erasure.getQualifiedName())) {
            return true;
        }

        for (ITypeBinding superInterface : erasure.getInterfaces()) {
            if (targets(superInterface, name)) {
                return true;
            }
        }

        return targets(erasure.getSuperclass(), name);
    }
}
