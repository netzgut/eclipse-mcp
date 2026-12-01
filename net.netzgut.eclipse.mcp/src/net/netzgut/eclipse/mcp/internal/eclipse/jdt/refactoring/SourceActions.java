package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.NodeFinder;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;
import org.eclipse.jdt.core.dom.rewrite.ImportRewrite;
import org.eclipse.jdt.core.dom.rewrite.ImportRewrite.ImportRewriteContext;
import org.eclipse.jdt.core.dom.rewrite.ListRewrite;
import org.eclipse.jdt.core.refactoring.CompilationUnitChange;
import org.eclipse.jdt.internal.core.manipulation.StubUtility;
import org.eclipse.jdt.internal.corext.codemanipulation.AddGetterSetterOperation;
import org.eclipse.jdt.internal.corext.codemanipulation.CodeGenerationSettings;
import org.eclipse.jdt.internal.corext.codemanipulation.ContextSensitiveImportRewriteContext;
import org.eclipse.jdt.internal.corext.codemanipulation.GenerateHashCodeEqualsOperation;
import org.eclipse.jdt.internal.corext.codemanipulation.GetterSetterUtil;
import org.eclipse.jdt.internal.corext.codemanipulation.IRequestQuery;
import org.eclipse.jdt.internal.corext.codemanipulation.StubUtility2Core;
import org.eclipse.jdt.internal.corext.codemanipulation.tostringgeneration.GenerateToStringOperation;
import org.eclipse.jdt.internal.corext.dom.Bindings;
import org.eclipse.jdt.internal.corext.dom.IASTSharedValues;
import org.eclipse.jdt.internal.corext.refactoring.util.RefactoringASTParser;
import org.eclipse.jdt.internal.corext.util.MethodsSourcePositionComparator;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.eclipse.text.edits.MultiTextEdit;
import org.eclipse.text.edits.TextEdit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.MemberPattern;

/// Eclipse's Source menu as a refactoring: overrides, getters and setters, constructors, `equals` and `hashCode`, and
/// `toString`, generated as the menu generates them for the project.
///
/// Getters and setters, `equals` and `hashCode`, and `toString` come from JDT's operations. Overrides and constructors
/// come from `StubUtility2Core`, the stub generator those operations use, in one rewrite, so a member that exists can
/// be replaced in place. Uses JDT's internal classes throughout.
@NullMarked
public final class SourceActions {

    /// The generators.
    public enum Action {
        OVERRIDE("override"),
        ACCESSORS("accessors"),
        CONSTRUCTOR("constructor"),
        EQUALS_HASH_CODE("equalsHashCode"),
        TO_STRING("toString");

        private final String argument;

        Action(String argument) {
            this.argument = argument;
        }

        /// The action an argument names, such as `equalsHashCode`; absent for an unknown one.
        public static @Nullable Action of(String argument) {
            for (Action action : values()) {
                if (action.argument.equals(argument)) {
                    return action;
                }
            }

            return null;
        }

        public String argument() {
            return this.argument;
        }
    }

    /// What to generate.
    ///
    /// @param fields the fields to use; empty for the default of `equalsHashCode` and `toString`, every field that is
    ///            neither static nor transient
    /// @param getters for `accessors`: generate getters
    /// @param setters for `accessors`: generate setters
    /// @param methods for `override`: the methods to override; empty for every abstract one
    /// @param superConstructors for `constructor`: the super constructors to call, by their parameters
    /// @param insertBefore the member to insert before; absent for the end of the type
    /// @param replace replace a member that exists, rather than refusing
    public record Request(Action action,
                          IType type,
                          List<IField> fields,
                          boolean getters,
                          boolean setters,
                          List<MemberPattern> methods,
                          List<MemberPattern> superConstructors,
                          @Nullable IJavaElement insertBefore,
                          boolean replace) {

        public Request {
            fields = List.copyOf(fields);
            methods = List.copyOf(methods);
            superConstructors = List.copyOf(superConstructors);
        }
    }

    /// Why nothing is generated.
    private static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    private static final String SEPARATOR = ", ";

    private SourceActions() {
        // Static functions only
    }

    /// The refactoring that generates what `request` asks for. Its final check parses the type's file and computes the
    /// edit; what cannot be generated is a fatal error of that check.
    public static Generation refactoring(Request request, //
                                         String name) {
        return new Generation(request, name);
    }

    /// The refactoring, and after its final check, the members it generates.
    public static final class Generation extends Refactoring {

        private final Request      request;
        private final String       name;
        private final List<String> generated = new ArrayList<>();
        private @Nullable TextEdit edit;

        private Generation(Request request, //
                           String name) {
            this.request = request;
            this.name = name;
        }

        /// The generated members, such as `getName()`, in the order generated.
        public List<String> generated() {
            return List.copyOf(this.generated);
        }

        @Override
        public String getName() {
            return this.name;
        }

        @Override
        public RefactoringStatus checkInitialConditions(@Nullable IProgressMonitor monitor) {
            return new RefactoringStatus();
        }

        @Override
        public RefactoringStatus checkFinalConditions(@Nullable IProgressMonitor monitor) throws CoreException {
            this.generated.clear();
            try {
                this.edit = generate(this.request, this.generated, monitor);
                return new RefactoringStatus();
            }
            catch (Refused refused) {
                return RefactoringStatus.createFatalErrorStatus(refused.getMessage());
            }
        }

        @Override
        public Change createChange(@Nullable IProgressMonitor monitor) {
            TextEdit computed = this.edit;
            if (computed == null) {
                throw new IllegalStateException("createChange before checkFinalConditions");
            }

            CompilationUnitChange change = new CompilationUnitChange(this.name, this.request.type().getCompilationUnit());
            change.setEdit(computed);
            return change;
        }
    }

    private static TextEdit generate(Request request, //
                                     List<String> generated,
                                     @Nullable IProgressMonitor monitor) throws CoreException, Refused {
        IType type = request.type();
        ICompilationUnit unit = type.getCompilationUnit();
        CompilationUnit ast = new RefactoringASTParser(IASTSharedValues.SHARED_AST_LEVEL).parse(unit, true, monitor);
        AbstractTypeDeclaration declaration = declaration(ast, type);
        ITypeBinding binding = declaration.resolveBinding();
        if (binding == null) {
            throw new Refused("Eclipse cannot resolve %s; fix the compile errors around it first.".formatted(type.getFullyQualifiedName('.')));
        }

        CodeGenerationSettings settings = CodeSettings.generation(unit.getJavaProject());
        return switch (request.action()) {
            case ACCESSORS -> accessors(request, ast, settings, generated, monitor);
            case EQUALS_HASH_CODE -> equalsHashCode(request, ast, binding, settings, generated, monitor);
            case TO_STRING -> toString(request, ast, binding, generated, monitor);
            case OVERRIDE, CONSTRUCTOR -> stubs(request, ast, declaration, binding, settings, generated, monitor);
        };
    }

    private static TextEdit accessors(Request request,
                                      CompilationUnit ast,
                                      CodeGenerationSettings settings,
                                      List<String> generated,
                                      @Nullable IProgressMonitor monitor) throws CoreException, Refused {
        List<IField> both = new ArrayList<>();
        List<IField> getters = new ArrayList<>();
        List<IField> setters = new ArrayList<>();
        List<String> existing = new ArrayList<>();
        for (IField field : request.fields()) {
            String type = Signature.toString(field.getTypeSignature());
            boolean setter = request.setters();
            if (setter && Flags.isFinal(field.getFlags())) {
                throw new Refused("%s is final and gets no setter. Pass setters: false, or leave it out of fields.".formatted(field.getElementName()));
            }

            if (request.getters()) {
                String getterName = GetterSetterUtil.getGetterName(field, null);
                generated.add(getterName + "()");
                IMethod getter = GetterSetterUtil.getGetter(field);
                if (getter != null) {
                    existing.add(getterName + "()");
                }
            }

            if (setter) {
                String setterName = GetterSetterUtil.getSetterName(field, null);
                generated.add(setterName + "(" + type + ")");
                IMethod existingSetter = GetterSetterUtil.getSetter(field);
                if (existingSetter != null) {
                    existing.add(setterName + "(" + type + ")");
                }
            }

            if (request.getters() && setter) {
                both.add(field);
            }
            else if (request.getters()) {
                getters.add(field);
            }
            else if (setter) {
                setters.add(field);
            }
        }

        refuseExisting(existing, request);

        IRequestQuery regenerate = _ -> request.replace() ? IRequestQuery.NO : IRequestQuery.YES;
        AddGetterSetterOperation operation = new AddGetterSetterOperation(request.type(),
                                                                          getters.toArray(IField[]::new),
                                                                          setters.toArray(IField[]::new),
                                                                          both.toArray(IField[]::new),
                                                                          ast,
                                                                          regenerate,
                                                                          request.insertBefore(),
                                                                          settings,
                                                                          false,
                                                                          false);
        operation.run(monitor);
        return edit(operation.getResultingEdit());
    }

    private static TextEdit equalsHashCode(Request request,
                                           CompilationUnit ast,
                                           ITypeBinding binding,
                                           CodeGenerationSettings settings,
                                           List<String> generated,
                                           @Nullable IProgressMonitor monitor) throws CoreException, Refused {
        List<String> existing = new ArrayList<>();
        if (declared(binding, "equals", List.of("java.lang.Object"), false) != null) {
            existing.add("equals(Object)");
        }
        if (declared(binding, "hashCode", List.of(), false) != null) {
            existing.add("hashCode()");
        }

        refuseExisting(existing, request);
        generated.add("equals(Object)");
        generated.add("hashCode()");

        CodeSettings.EqualsStyle style = CodeSettings.equalsStyle();
        GenerateHashCodeEqualsOperation operation = new GenerateHashCodeEqualsOperation(binding,
                                                                                        fields(request, binding),
                                                                                        ast,
                                                                                        request.insertBefore(),
                                                                                        settings,
                                                                                        style.instanceOf(),
                                                                                        style.objectsHash(),
                                                                                        request.replace(),
                                                                                        false,
                                                                                        false);
        operation.setUseBlocksForThen(style.blocks());
        operation.run(monitor);
        return edit(operation.getResultingEdit());
    }

    private static TextEdit toString(Request request,
                                     CompilationUnit ast,
                                     ITypeBinding binding,
                                     List<String> generated,
                                     @Nullable IProgressMonitor monitor) throws CoreException, Refused {
        List<String> existing = new ArrayList<>();
        if (declared(binding, "toString", List.of(), false) != null) {
            existing.add("toString()");
        }

        refuseExisting(existing, request);
        generated.add("toString()");

        GenerateToStringOperation operation =
            GenerateToStringOperation.createOperation(binding,
                                                      fields(request, binding),
                                                      ast,
                                                      request.insertBefore(),
                                                      CodeSettings.toStringStyle(request.type().getJavaProject()),
                                                      false,
                                                      false);
        RefactoringStatus status = operation.checkConditions();
        if (status.hasError()) {
            throw new Refused(Objects.requireNonNullElse(status.getMessageMatchingSeverity(RefactoringStatus.ERROR),
                                                         "Eclipse cannot generate toString() with the chosen style."));
        }

        operation.run(monitor);
        return edit(operation.getResultingEdit());
    }

    /// Overrides and constructors, from the stub generator, in one rewrite.
    private static TextEdit stubs(Request request,
                                  CompilationUnit ast,
                                  AbstractTypeDeclaration declaration,
                                  ITypeBinding binding,
                                  CodeGenerationSettings settings,
                                  List<String> generated,
                                  @Nullable IProgressMonitor monitor) throws CoreException, Refused {
        ICompilationUnit unit = request.type().getCompilationUnit();
        ASTRewrite rewrite = ASTRewrite.create(ast.getAST());
        ImportRewrite imports = StubUtility.createImportRewrite(ast, true);
        ImportRewriteContext context = new ContextSensitiveImportRewriteContext(declaration, imports);
        ListRewrite members = rewrite.getListRewrite(declaration, declaration.getBodyDeclarationsProperty());
        @Nullable ASTNode insertion = StubUtility2Core.getNodeToInsertBefore(members, request.insertBefore());

        List<Stub> stubs = request.action() == Action.OVERRIDE ? overrides(request, ast, binding)
            : constructors(request, ast, binding);
        List<String> existing = new ArrayList<>();
        for (Stub stub : stubs) {
            if (stub.existing() != null) {
                existing.add(stub.label());
            }
        }

        refuseExisting(existing, request);

        for (Stub stub : stubs) {
            MethodDeclaration created;
            if (request.action() == Action.OVERRIDE) {
                created = StubUtility2Core.createImplementationStub(unit,
                                                                    rewrite,
                                                                    imports,
                                                                    context,
                                                                    stub.source(),
                                                                    binding,
                                                                    settings,
                                                                    binding.isInterface(),
                                                                    declaration);
            }
            else if (stub.fields().length == 0) {
                created = StubUtility2Core.createConstructorStub(unit,
                                                                 rewrite,
                                                                 imports,
                                                                 context,
                                                                 stub.source(),
                                                                 binding.getName(),
                                                                 constructorModifiers(binding),
                                                                 true,
                                                                 true,
                                                                 settings);
            }
            else {
                @Nullable IMethodBinding superConstructor = stub.source().getParameterTypes().length == 0 ? null : stub.source();
                created = StubUtility2Core.createConstructorStub(unit,
                                                                 rewrite,
                                                                 imports,
                                                                 context,
                                                                 binding,
                                                                 superConstructor,
                                                                 stub.fields(),
                                                                 constructorModifiers(binding),
                                                                 settings);
            }

            generated.add(stub.label());
            @Nullable IMethodBinding previous = stub.existing();
            @Nullable MethodDeclaration old = previous == null ? null
                : (MethodDeclaration) ast.findDeclaringNode(previous);
            if (old != null) {
                rewrite.replace(old, created, null);
            }
            else if (insertion != null) {
                members.insertBefore(created, insertion, null);
            }
            else {
                members.insertLast(created, null);
            }
        }

        MultiTextEdit edit = new MultiTextEdit();
        edit.addChild(imports.rewriteImports(monitor));
        edit.addChild(rewrite.rewriteAST());
        return edit;
    }

    /// One member the stub generator writes.
    ///
    /// @param source the inherited method to override, or the super constructor to call
    /// @param fields for a constructor from fields, the fields it assigns
    /// @param label how the result names the generated member
    /// @param existing the declared member it replaces; absent when there is none
    private record Stub(IMethodBinding source,
                        IVariableBinding[] fields,
                        String label,
                        @Nullable IMethodBinding existing) {
    }

    private static List<Stub> overrides(Request request, //
                                        CompilationUnit ast,
                                        ITypeBinding binding) throws Refused {
        List<IMethodBinding> chosen = new ArrayList<>();
        if (request.methods().isEmpty()) {
            chosen.addAll(Arrays.asList(StubUtility2Core.getUnimplementedMethods(binding,
                                                                                 StubUtility2Core.IMPLEMENT_RECORD_SYNTHETICS)));
            if (chosen.isEmpty()) {
                throw new Refused("%s has no abstract method left to implement. Name the methods to override in methods.".formatted(binding.getName()));
            }
        }
        else {
            List<IMethodBinding> overridable = overridable(ast, binding);
            for (MemberPattern pattern : request.methods()) {
                List<IMethodBinding> matches = new ArrayList<>();
                for (IMethodBinding method : overridable) {
                    // compareTo(Object) names compareTo(Foo) of Comparable<Foo> by the erasure of its declaration
                    if (pattern.matches(method.getName(), parameters(method))
                        || pattern.matches(method.getName(), parameters(method.getMethodDeclaration()))) {
                        matches.add(method);
                    }
                }

                if (matches.isEmpty()) {
                    throw new Refused(noMatch(binding, pattern, overridable));
                }

                if (matches.size() > 1) {
                    throw new Refused("%s matches %d inherited methods: %s. Add the parameter types, such as %s."
                                                                                                                 .formatted(pattern.text(),
                                                                                                                            matches.size(),
                                                                                                                            String.join(SEPARATOR,
                                                                                                                                        matches.stream()
                                                                                                                                               .map(SourceActions::label)
                                                                                                                                               .toList()),
                                                                                                                            label(matches.getFirst())));
                }

                chosen.add(matches.getFirst());
            }
        }

        chosen.sort(new MethodsSourcePositionComparator(binding));
        List<Stub> stubs = new ArrayList<>();
        for (IMethodBinding method : chosen) {
            stubs.add(new Stub(method,
                               new IVariableBinding[0],
                               label(method),
                               declared(binding, method.getName(), parameters(method), false)));
        }

        return stubs;
    }

    /// The refusal for a pattern that matches no overridable method: it names those of the same name, or else all.
    private static String noMatch(ITypeBinding binding, //
                                  MemberPattern pattern,
                                  List<IMethodBinding> overridable) {
        List<String> named = overridable.stream()
                                        .filter(method -> method.getName().equals(pattern.name()))
                                        .map(SourceActions::label)
                                        .distinct()
                                        .toList();
        List<String> candidates = named.isEmpty()
            ? overridable.stream().map(SourceActions::label).distinct().sorted().toList()
            : named;

        return "%s inherits no method %s that it can override. It can override %s.".formatted(binding.getName(),
                                                                                              pattern.text(),
                                                                                              String.join(SEPARATOR,
                                                                                                          candidates));
    }

    /// The inherited methods `binding` can override, and those it overrides already, so they can be replaced.
    private static List<IMethodBinding> overridable(CompilationUnit ast, //
                                                    ITypeBinding binding) {
        List<IMethodBinding> methods =
            new ArrayList<>(Arrays.asList(StubUtility2Core.getOverridableMethods(ast.getAST(), binding, false)));
        for (IMethodBinding declared : binding.getDeclaredMethods()) {
            @Nullable IMethodBinding overridden =
                declared.isConstructor() ? null : Bindings.findOverriddenMethod(declared, false);
            if (overridden != null && methods.stream().noneMatch(method -> method.isEqualTo(overridden))) {
                methods.add(overridden);
            }
        }

        return methods;
    }

    private static List<Stub> constructors(Request request, //
                                           CompilationUnit ast,
                                           ITypeBinding binding) throws CoreException, Refused {
        IMethodBinding[] visible = binding.isEnum() ? new IMethodBinding[] { objectConstructor(ast) }
            : StubUtility2Core.getVisibleConstructors(binding, false, true);
        List<IMethodBinding> supers = new ArrayList<>();
        for (MemberPattern pattern : request.superConstructors()) {
            @Nullable IMethodBinding match = null;
            for (IMethodBinding constructor : visible) {
                if (pattern.matches("", parameters(constructor))) {
                    match = constructor;
                }
            }

            if (match == null) {
                throw new Refused("The superclass of %s has no visible constructor %s. It has: %s.".formatted(binding.getName(),
                                                                                                           pattern.text(),
                                                                                                           String.join(SEPARATOR,
                                                                                                                       Arrays.stream(visible)
                                                                                                                             .map(constructor -> "("
                                                                                                                                                 + String.join(SEPARATOR,
                                                                                                                                                               simple(parameters(constructor)))
                                                                                                                                                 + ")")
                                                                                                                             .toList())));
            }

            supers.add(match);
        }

        List<Stub> stubs = new ArrayList<>();
        if (request.fields().isEmpty()) {
            if (supers.isEmpty()) {
                throw new Refused("A constructor needs fields, superConstructors, or both.");
            }

            for (IMethodBinding superConstructor : supers) {
                stubs.add(constructor(binding, superConstructor, new IVariableBinding[0]));
            }

            return stubs;
        }

        if (supers.size() > 1) {
            throw new Refused("A constructor from fields calls one super constructor; %d are named.".formatted(supers.size()));
        }

        IMethodBinding superConstructor = supers.isEmpty() ? noArguments(binding, visible) : supers.getFirst();
        stubs.add(constructor(binding, superConstructor, fields(request, binding)));
        return stubs;
    }

    private static Stub constructor(ITypeBinding binding,
                                    IMethodBinding superConstructor,
                                    IVariableBinding[] fields) {
        List<String> parameters = new ArrayList<>(parameters(superConstructor));
        for (IVariableBinding field : fields) {
            parameters.add(field.getType().getErasure().getQualifiedName());
        }

        String label = binding.getName() + "(" + String.join(SEPARATOR, simple(parameters)) + ")";
        return new Stub(superConstructor, fields, label, declared(binding, binding.getName(), parameters, true));
    }

    private static IMethodBinding noArguments(ITypeBinding binding, //
                                              IMethodBinding[] visible) throws Refused {
        for (IMethodBinding constructor : visible) {
            if (constructor.getParameterTypes().length == 0) {
                return constructor;
            }
        }

        throw new Refused("The superclass of %s has no constructor without arguments. Name the one to call in superConstructors.".formatted(binding.getName()));
    }

    private static IMethodBinding objectConstructor(CompilationUnit ast) throws Refused {
        ITypeBinding object = ast.getAST().resolveWellKnownType("java.lang.Object");
        for (IMethodBinding method : object.getDeclaredMethods()) {
            if (method.isConstructor()) {
                return method;
            }
        }

        throw new Refused("Eclipse cannot resolve the constructor of java.lang.Object.");
    }

    /// The modifiers of a generated constructor: none in an enum, where it is private anyway, public otherwise.
    private static int constructorModifiers(ITypeBinding binding) {
        return binding.isEnum() ? 0 : Modifier.PUBLIC;
    }

    /// The method or constructor `binding` declares with that name and those erased parameter types; absent when it
    /// declares none.
    private static @Nullable IMethodBinding declared(ITypeBinding binding,
                                                     String name,
                                                     List<String> parameters,
                                                     boolean constructor) {
        for (IMethodBinding method : binding.getDeclaredMethods()) {
            if (method.isConstructor() == constructor
                && method.isDefaultConstructor() == false
                && method.isSyntheticRecordMethod() == false
                && isMethod(method, name, parameters)) {
                return method;
            }
        }

        return null;
    }

    private static boolean isMethod(IMethodBinding method, //
                                    String name,
                                    List<String> parameters) {
        return method.getName().equals(name) && parameters(method).equals(parameters);
    }

    /// The bindings of the request's fields, or of every field that is neither static nor transient.
    private static IVariableBinding[] fields(Request request, //
                                             ITypeBinding binding) throws CoreException, Refused {
        List<IVariableBinding> fields = new ArrayList<>();
        List<IField> named = request.fields();
        if (named.isEmpty()) {
            // In source order: a binding lists its fields sorted by name
            named = new ArrayList<>();
            for (IField field : request.type().getFields()) {
                int flags = field.getFlags();
                if (Flags.isStatic(flags) == false && Flags.isTransient(flags) == false && field.isEnumConstant() == false) {
                    named.add(field);
                }
            }
        }

        for (IField field : named) {
            @Nullable IVariableBinding match = null;
            for (IVariableBinding declared : binding.getDeclaredFields()) {
                if (declared.getName().equals(field.getElementName())) {
                    match = declared;
                }
            }

            if (match == null) {
                throw new Refused("Eclipse cannot resolve the field %s.".formatted(field.getElementName()));
            }

            fields.add(match);
        }

        return fields.toArray(IVariableBinding[]::new);
    }

    private static void refuseExisting(List<String> existing, //
                                       Request request) throws Refused {
        if (existing.isEmpty() || request.replace()) {
            return;
        }

        throw new Refused(("%s exists already in %s. Pass replace: true to generate it again; the diff then shows the "
                           + "old code as removed.").formatted(String.join(SEPARATOR, existing),
                                                              request.type().getElementName()));
    }

    private static AbstractTypeDeclaration declaration(CompilationUnit ast, //
                                                       IType type) throws CoreException, Refused {
        @Nullable ASTNode node = NodeFinder.perform(ast, type.getNameRange());
        while (node != null && (node instanceof AbstractTypeDeclaration) == false) {
            node = node.getParent();
        }

        if (node instanceof AbstractTypeDeclaration declaration) {
            return declaration;
        }

        throw new Refused("Eclipse cannot find the declaration of %s in its file.".formatted(type.getFullyQualifiedName('.')));
    }

    /// The erased, qualified parameter types of `method`.
    private static List<String> parameters(IMethodBinding method) {
        return Arrays.stream(method.getParameterTypes()).map(type -> type.getErasure().getQualifiedName()).toList();
    }

    private static List<String> simple(List<String> qualified) {
        return qualified.stream().map(name -> name.substring(name.lastIndexOf('.') + 1)).toList();
    }

    private static String label(IMethodBinding method) {
        return method.getName() + "(" + String.join(SEPARATOR, simple(parameters(method))) + ")";
    }

    private static TextEdit edit(@Nullable TextEdit edit) {
        return edit == null ? new MultiTextEdit() : edit;
    }
}
