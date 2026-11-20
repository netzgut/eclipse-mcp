package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.Block;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.DoStatement;
import org.eclipse.jdt.core.dom.EmptyStatement;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.Initializer;
import org.eclipse.jdt.core.dom.LabeledStatement;
import org.eclipse.jdt.core.dom.LambdaExpression;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.PrimitiveType;
import org.eclipse.jdt.core.dom.ReturnStatement;
import org.eclipse.jdt.core.dom.Statement;
import org.eclipse.jdt.core.dom.SwitchCase;
import org.eclipse.jdt.core.dom.ThrowStatement;
import org.eclipse.jdt.core.dom.TryStatement;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.TypeDeclarationStatement;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;
import org.eclipse.jdt.core.dom.VariableDeclarationStatement;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Finds the line a line breakpoint can stop at: the first line with code at or after a given line, within the method,
/// constructor, initializer or field initializer that holds it.
///
/// A line has code where a statement starts, where a field initializer or an expression lambda starts, and at the
/// closing brace of a method that returns nothing and does not end in `return` or `throw`. A statement that compiles to
/// nothing on its own line, such as `try {`, `do {`, a `case` label or a declaration without an initializer, does
/// not count.
@NullMarked
public final class LineLocator {

    /// A line with code.
    ///
    /// @param offset the character offset where the code on that line starts
    public record Location(int line, //
                           int offset) {
    }

    private LineLocator() {
        // Static functions only
    }

    /// The first line with code at or after `line`, within the body that holds `line`. Absent when no method,
    /// constructor, initializer or field initializer holds it, or none of its code is on or after it.
    public static @Nullable Location codeLine(CompilationUnit unit, //
                                              int line) {
        Collector collector = new Collector(unit);
        unit.accept(collector);

        Body body = collector.innermost(line);
        if (body == null) {
            return null;
        }

        var found = collector.code.ceilingEntry(line);
        if (found == null || found.getKey() > body.endLine()) {
            return null;
        }

        return new Location(found.getKey(), //
                            found.getValue());
    }

    /// The lines a declaration spans.
    private record Body(int startLine, //
                        int endLine) {

        boolean holds(int line) {
            return line >= this.startLine && line <= this.endLine;
        }

        int span() {
            return this.endLine - this.startLine;
        }
    }

    private static final class Collector extends ASTVisitor {

        private final CompilationUnit           unit;
        private final List<Body>                bodies = new ArrayList<>();
        private final TreeMap<Integer, Integer> code   = new TreeMap<>();

        Collector(CompilationUnit unit) {
            this.unit = unit;
        }

        @Nullable
        Body innermost(int line) {
            Body innermost = null;
            for (Body body : this.bodies) {
                if (body.holds(line) && (innermost == null || body.span() < innermost.span())) {
                    innermost = body;
                }
            }

            return innermost;
        }

        @Override
        public boolean preVisit2(@Nullable ASTNode node) {
            if (node instanceof Statement statement && hasCode(statement)) {
                addCode(statement.getStartPosition());
            }

            return true;
        }

        @Override
        public boolean visit(@Nullable MethodDeclaration method) {
            if (method == null || method.getBody() == null) {
                return true;
            }

            Block body = method.getBody();
            addBody(method);
            if (returnsNothing(method) && endsAbruptly(body) == false) {
                addCode(body.getStartPosition() + body.getLength() - 1);
            }

            return true;
        }

        @Override
        public boolean visit(@Nullable Initializer initializer) {
            if (initializer != null) {
                addBody(initializer);
            }

            return true;
        }

        @Override
        public boolean visit(@Nullable VariableDeclarationFragment fragment) {
            if (fragment != null
                && fragment.getParent() instanceof FieldDeclaration
                && fragment.getInitializer() != null) {
                addBody(fragment);
                addCode(fragment.getInitializer().getStartPosition());
            }

            return true;
        }

        @Override
        public boolean visit(@Nullable LambdaExpression lambda) {
            if (lambda != null && lambda.getBody() instanceof Expression expression) {
                addCode(expression.getStartPosition());
            }

            return true;
        }

        private static boolean hasCode(Statement statement) {
            return switch (statement) {
                case Block _,EmptyStatement _,SwitchCase _,TryStatement _,DoStatement _,LabeledStatement _,TypeDeclarationStatement _ -> false;
                case VariableDeclarationStatement declaration -> hasInitializer(declaration);
                default -> true;
            };
        }

        private static boolean hasInitializer(VariableDeclarationStatement declaration) {
            for (Object fragment : declaration.fragments()) {
                if (fragment instanceof VariableDeclarationFragment variable && variable.getInitializer() != null) {
                    return true;
                }
            }

            return false;
        }

        private static boolean returnsNothing(MethodDeclaration method) {
            if (method.isConstructor()) {
                return true;
            }

            Type type = method.getReturnType2();
            return type instanceof PrimitiveType primitive && primitive.getPrimitiveTypeCode() == PrimitiveType.VOID;
        }

        private static boolean endsAbruptly(Block body) {
            List<?> statements = body.statements();
            if (statements.isEmpty()) {
                return false;
            }

            Object last = statements.getLast();
            return last instanceof ReturnStatement || last instanceof ThrowStatement;
        }

        private void addBody(ASTNode node) {
            int start = this.unit.getLineNumber(node.getStartPosition());
            int end = this.unit.getLineNumber(node.getStartPosition() + node.getLength() - 1);
            if (start > 0 && end > 0) {
                this.bodies.add(new Body(start, end));
            }
        }

        private void addCode(int offset) {
            int line = this.unit.getLineNumber(offset);
            if (line > 0) {
                this.code.merge(line, offset, Math::min);
            }
        }
    }
}
