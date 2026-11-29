package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.internal.corext.refactoring.ParameterInfo;
import org.eclipse.jdt.internal.corext.refactoring.structure.ChangeSignatureProcessor;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.eclipse.ltk.core.refactoring.participants.ProcessorBasedRefactoring;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Eclipse's change signature refactoring for one method or constructor, built from JDT's internal processor. Every
/// caller and overriding method follows.
@NullMarked
public final class SignatureChange {

    /// A parameter of the signature as it is.
    public record OldParameter(String name, String type) {}

    private final ChangeSignatureProcessor processor;
    private final List<ParameterInfo>      old;
    private @Nullable String               newSignature;

    private SignatureChange(ChangeSignatureProcessor processor) {
        this.processor = processor;
        this.old = List.copyOf(processor.getParameterInfos());
    }

    public static SignatureChange of(IMethod method) throws CoreException {
        return new SignatureChange(new ChangeSignatureProcessor(method));
    }

    /// The parameters as they are, in their order. A varargs type ends with `...`.
    public List<OldParameter> parameters() {
        return this.old.stream().map(info -> new OldParameter(info.getOldName(), info.getOldTypeName())).toList();
    }

    /// Configures the change and returns the refactoring. Call it once.
    ///
    /// @param parameters the new parameter list in its order, or `null` to keep it; an old parameter not in it is
    ///                   removed
    /// @param returnType the new return type, or `null` to keep it
    /// @param visibility the new visibility, or `null` to keep it
    /// @param keepDelegate keep the old signature as a deprecated method that calls the new one
    public Refactoring refactoring(@Nullable List<NewParameter> parameters, //
                                   @Nullable String returnType,
                                   @Nullable Visibility visibility,
                                   boolean keepDelegate) {
        if (parameters != null) {
            List<ParameterInfo> infos = this.processor.getParameterInfos();
            infos.clear();
            List<ParameterInfo> deleted = new ArrayList<>(this.old);
            for (NewParameter parameter : parameters) {
                infos.add(switch (parameter) {
                    case NewParameter.Kept kept -> kept(kept, deleted);
                    case NewParameter.Added added -> ParameterInfo.createInfoForAddedParameter(added.type(),
                                                                                               added.name(),
                                                                                               added.defaultValue());
                });
            }

            deleted.forEach(ParameterInfo::markAsDeleted);
            infos.addAll(deleted);
        }

        if (returnType != null) {
            this.processor.setNewReturnTypeName(returnType);
        }

        if (visibility != null) {
            this.processor.setVisibility(visibility.modifier());
        }

        this.processor.setDelegateUpdating(keepDelegate);
        this.processor.setDeprecateDelegates(keepDelegate);
        // The processor knows the thrown exceptions only after its initial check, and the method's handle is gone
        // after a change of its parameter types, so the signature is read in between
        return new ConfiguredAfterInitialCheck<>(new ProcessorBasedRefactoring(this.processor), _ -> {
            try {
                this.newSignature = this.processor.getNewMethodSignature();
            }
            catch (JavaModelException e) {
                this.newSignature = null;
            }
        });
    }

    /// The signature after the change, such as `public int Shop.total(int count, Locale locale)`. Known once the
    /// refactoring passed its initial check, `null` before.
    public @Nullable String newSignature() {
        return this.newSignature;
    }

    private ParameterInfo kept(NewParameter.Kept kept, //
                               List<ParameterInfo> deleted) {
        ParameterInfo info = this.old.get(kept.index());
        deleted.remove(info);
        if (kept.name() != null) {
            info.setNewName(kept.name());
        }

        if (kept.type() != null) {
            info.setNewTypeName(kept.type());
        }

        return info;
    }
}
