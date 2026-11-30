package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.internal.corext.util.MethodOverrideTester;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Which method of a subtype overrides a given method.
///
/// JDT's internal `MethodOverrideTester` decides first. It substitutes type arguments, so `save(User)` in a
/// `Repository<User>` overrides `save(T)`. An anonymous class written with the diamond, `new Repository<>() {...}`, has
/// no type arguments in the Java model, so the tester misses its overrides. For a candidate of the same name and
/// arity, the compiler's bindings decide then.
@NullMarked
public final class Overrides {

    private Overrides() {
    }

    /// The method of `subtype` that overrides `overridden`, absent when `subtype` declares none.
    ///
    /// @param hierarchy a hierarchy that holds `subtype` and the path up to the type declaring `overridden`
    public static @Nullable IMethod in(IType subtype, //
                                       IMethod overridden,
                                       ITypeHierarchy hierarchy) throws JavaModelException {
        IMethod found = new MethodOverrideTester(subtype, hierarchy).findOverridingMethodInType(subtype, overridden);
        if (found != null) {
            return found;
        }

        return byBindings(subtype, overridden);
    }

    private static @Nullable IMethod byBindings(IType subtype, //
                                                IMethod overridden) throws JavaModelException {
        List<IMethod> candidates = new ArrayList<>();
        for (IMethod method : subtype.getMethods()) {
            int flags = method.getFlags();
            if (method.getElementName().equals(overridden.getElementName())
                && method.getNumberOfParameters() == overridden.getNumberOfParameters()
                && method.isConstructor() == false
                && Flags.isStatic(flags) == false
                && Flags.isPrivate(flags) == false) {
                candidates.add(method);
            }
        }

        if (candidates.isEmpty()) {
            return null;
        }

        IJavaElement[] elements = new IJavaElement[candidates.size() + 1];
        elements[0] = overridden;
        for (int index = 0; index < candidates.size(); index++) {
            elements[index + 1] = candidates.get(index);
        }

        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setProject(subtype.getJavaProject());
        IBinding[] bindings = parser.createBindings(elements, null);
        if ((bindings[0] instanceof IMethodBinding) == false) {
            return null;
        }

        IMethodBinding target = (IMethodBinding) bindings[0];
        for (int index = 1; index < bindings.length; index++) {
            if (bindings[index] instanceof IMethodBinding candidate && candidate.overrides(target)) {
                return candidates.get(index - 1);
            }
        }

        return null;
    }
}
