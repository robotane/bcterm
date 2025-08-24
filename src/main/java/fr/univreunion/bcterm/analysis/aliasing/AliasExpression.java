package fr.univreunion.bcterm.analysis.aliasing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Aliasing expression {@code E ∈ 𝔼_τ}.
 *
 * <p>Def 4 of Nikolić &amp; Spoto ICTAC 2012, p.78:
 * {@code 𝔼_τ ∋ E ::= n | v | E₁ ⊕ E₂ | E.f | E₀.m(E₁,…,Eₙ)}
 * where {@code n ∈ ℤ}, {@code v ∈ dom(τ)}, {@code ⊕ ∈ {+,−,×,÷,%}},
 * {@code f ∈ ℱ_τ} and {@code m ∈ ℳ_τ}.
 *
 * <p>Height (§3 end / p.86): the analysis bounds expression height to keep
 * {@code 𝔼_τ} finite.  {@link #MAX_HEIGHT} = 3 is used throughout — three
 * levels covers {@code E.f.g.h} chains, which the paper's experiments confirm
 * is sufficient for real-world programs.
 *
 * <p>Java 8 — no sealed types; concrete subclasses are public static inner classes.
 */
public abstract class AliasExpression {

    /**
     * Maximum height of an alias expression.
     *
     * <p>Rationale (§3, p.86): "we fix an upper bound on the height of the
     * alias expressions (e.g., a maximal number of field accesses and method
     * invocations) which makes the abstract domain A_τ finite."  Height = 3
     * covers up to three field-access or method-call levels, which the paper's
     * experiments show is enough for Android benchmark programs.
     */
    public static final int MAX_HEIGHT = 3;

    /** Height of this expression (0 for atoms, 1+max(sub) for compound). */
    public abstract int height();

    /**
     * Def 5 — variables occurring in this expression.
     */
    public abstract Set<String> vars();

    /**
     * Def 5 — fields that might be read during evaluation of this expression.
     * Callers provide the set of fields possibly read by each method (conservative
     * over-approximation); this method uses that to handle method-call sub-expressions.
     */
    public abstract Set<String> flds();

    /**
     * Returns a new expression with all occurrences of {@code oldVar} replaced
     * by {@code replacement}.  Used by arc rules #1, #3, #9 (variable renaming
     * and substitution).
     */
    public abstract AliasExpression substitute(String oldVar, AliasExpression replacement);

    // =========================================================================
    // Static factory helpers
    // =========================================================================

    /** Creates a variable expression for a local or stack variable. */
    public static Var var(String name) {
        return new Var(name);
    }

    /** Creates an integer-literal expression. */
    public static IntLiteral intLit(int value) {
        return new IntLiteral(value);
    }

    /** Creates a field-access expression {@code receiver.field}, if height allows. */
    public static AliasExpression fieldAccess(AliasExpression receiver, String field) {
        if (receiver.height() + 1 > MAX_HEIGHT) return null;
        return new FieldAccess(receiver, field);
    }

    /** Creates a method-call expression, if height allows. */
    public static AliasExpression methodCall(AliasExpression receiver, String method,
                                              List<AliasExpression> args) {
        if (receiver.height() + 1 > MAX_HEIGHT) return null;
        return new MethodCall(receiver, method, args);
    }

    /** Creates a binary-operation expression {@code left ⊕ right}, if height allows. */
    public static AliasExpression binOp(AliasExpression left, AliasExpression right) {
        if (Math.max(left.height(), right.height()) + 1 > MAX_HEIGHT) return null;
        return new BinOp(left, right);
    }

    // =========================================================================
    // Utility: generate all expressions in 𝔼_τ up to MAX_HEIGHT for a given
    // set of variable names, field names, and method names.
    // Used by AliasingAnalysis to construct the bottom element of the lattice.
    // =========================================================================

    /**
     * Generates all alias expressions over the given variable set, field set,
     * and method set, up to {@link #MAX_HEIGHT}.  The result is finite and
     * serves as the "all possible expressions" bottom of the ⊑ lattice
     * (Definition 10, Nikolić &amp; Spoto ICTAC 2012).
     */
    public static Set<AliasExpression> generateAll(Set<String> vars,
                                                    Set<String> fields,
                                                    Set<String> methods) {
        Set<AliasExpression> current = new LinkedHashSet<AliasExpression>();
        // Height 0: variables
        for (String v : vars) {
            current.add(var(v));
        }
        // Height 1..MAX_HEIGHT: extend by field accesses and method calls
        Set<AliasExpression> frontier = new LinkedHashSet<AliasExpression>(current);
        for (int h = 1; h <= MAX_HEIGHT; h++) {
            Set<AliasExpression> next = new LinkedHashSet<AliasExpression>();
            for (AliasExpression base : frontier) {
                for (String f : fields) {
                    AliasExpression e = fieldAccess(base, f);
                    if (e != null && current.add(e)) next.add(e);
                }
                for (String m : methods) {
                    AliasExpression e = methodCall(base, m, Collections.<AliasExpression>emptyList());
                    if (e != null && current.add(e)) next.add(e);
                }
            }
            frontier = next;
            if (frontier.isEmpty()) break;
        }
        return current;
    }

    // =========================================================================
    // Inner classes
    // =========================================================================

    /**
     * A local variable {@code l_i} or stack variable {@code s_j}.
     * In the paper's notation: {@code v ∈ dom(τ)}.
     */
    public static final class Var extends AliasExpression {
        private final String name;

        public Var(String name) {
            this.name = name;
        }

        public String getName() { return name; }

        @Override public int height() { return 0; }

        @Override
        public Set<String> vars() {
            Set<String> s = new LinkedHashSet<String>();
            s.add(name);
            return s;
        }

        @Override public Set<String> flds() { return Collections.emptySet(); }

        @Override
        public AliasExpression substitute(String oldVar, AliasExpression replacement) {
            return name.equals(oldVar) ? replacement : this;
        }

        @Override public boolean equals(Object o) {
            return o instanceof Var && name.equals(((Var) o).name);
        }
        @Override public int hashCode() { return Objects.hash("Var", name); }
        @Override public String toString() { return name; }
    }

    /**
     * An integer literal {@code n ∈ ℤ}.
     */
    public static final class IntLiteral extends AliasExpression {
        private final int value;

        public IntLiteral(int value) { this.value = value; }

        public int getValue() { return value; }

        @Override public int height() { return 0; }
        @Override public Set<String> vars() { return Collections.emptySet(); }
        @Override public Set<String> flds() { return Collections.emptySet(); }

        @Override
        public AliasExpression substitute(String oldVar, AliasExpression replacement) {
            return this;
        }

        @Override public boolean equals(Object o) {
            return o instanceof IntLiteral && value == ((IntLiteral) o).value;
        }
        @Override public int hashCode() { return Objects.hash("IntLit", value); }
        @Override public String toString() { return String.valueOf(value); }
    }

    /**
     * A field-access expression {@code E.f}.
     * Def 4: {@code E ∈ 𝔼_τ, f ∈ ℱ_τ}.
     */
    public static final class FieldAccess extends AliasExpression {
        private final AliasExpression receiver;
        private final String field;

        public FieldAccess(AliasExpression receiver, String field) {
            this.receiver = receiver;
            this.field = field;
        }

        public AliasExpression getReceiver() { return receiver; }
        public String getField() { return field; }

        @Override public int height() { return receiver.height() + 1; }

        @Override
        public Set<String> vars() { return receiver.vars(); }

        @Override
        public Set<String> flds() {
            Set<String> s = new LinkedHashSet<String>(receiver.flds());
            s.add(field);
            return s;
        }

        @Override
        public AliasExpression substitute(String oldVar, AliasExpression replacement) {
            AliasExpression newReceiver = receiver.substitute(oldVar, replacement);
            if (newReceiver.height() + 1 > MAX_HEIGHT) return null;
            return new FieldAccess(newReceiver, field);
        }

        @Override public boolean equals(Object o) {
            if (!(o instanceof FieldAccess)) return false;
            FieldAccess fa = (FieldAccess) o;
            return field.equals(fa.field) && receiver.equals(fa.receiver);
        }
        @Override public int hashCode() { return Objects.hash("FA", receiver, field); }
        @Override public String toString() { return receiver + "." + field; }
    }

    /**
     * A method-call expression {@code E₀.m(E₁,…,Eₙ)}.
     * Def 4: the result of evaluating method {@code m} on receiver {@code E₀}
     * with arguments {@code E₁,…,Eₙ}.
     */
    public static final class MethodCall extends AliasExpression {
        private final AliasExpression receiver;
        private final String method;
        private final List<AliasExpression> args;

        public MethodCall(AliasExpression receiver, String method, List<AliasExpression> args) {
            this.receiver = receiver;
            this.method = method;
            this.args = Collections.unmodifiableList(new ArrayList<AliasExpression>(args));
        }

        public AliasExpression getReceiver() { return receiver; }
        public String getMethod() { return method; }
        public List<AliasExpression> getArgs() { return args; }

        @Override public int height() { return receiver.height() + 1; }

        @Override
        public Set<String> vars() {
            Set<String> s = new LinkedHashSet<String>(receiver.vars());
            for (AliasExpression a : args) s.addAll(a.vars());
            return s;
        }

        @Override
        public Set<String> flds() {
            Set<String> s = new LinkedHashSet<String>(receiver.flds());
            for (AliasExpression a : args) s.addAll(a.flds());
            return s;
        }

        @Override
        public AliasExpression substitute(String oldVar, AliasExpression replacement) {
            AliasExpression newReceiver = receiver.substitute(oldVar, replacement);
            if (newReceiver.height() + 1 > MAX_HEIGHT) return null;
            List<AliasExpression> newArgs = new ArrayList<AliasExpression>();
            for (AliasExpression a : args) {
                AliasExpression na = a.substitute(oldVar, replacement);
                if (na == null) return null;
                newArgs.add(na);
            }
            return new MethodCall(newReceiver, method, newArgs);
        }

        @Override public boolean equals(Object o) {
            if (!(o instanceof MethodCall)) return false;
            MethodCall mc = (MethodCall) o;
            return method.equals(mc.method) && receiver.equals(mc.receiver) && args.equals(mc.args);
        }
        @Override public int hashCode() { return Objects.hash("MC", receiver, method, args); }
        @Override public String toString() {
            StringBuilder sb = new StringBuilder(receiver.toString()).append('.').append(method).append('(');
            for (int i = 0; i < args.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(args.get(i));
            }
            return sb.append(')').toString();
        }
    }

    /**
     * A binary arithmetic expression {@code E₁ ⊕ E₂}.
     * Def 4: {@code ⊕ ∈ {+,−,×,÷,%}}.
     */
    public static final class BinOp extends AliasExpression {
        private final AliasExpression left;
        private final AliasExpression right;

        public BinOp(AliasExpression left, AliasExpression right) {
            this.left = left;
            this.right = right;
        }

        public AliasExpression getLeft() { return left; }
        public AliasExpression getRight() { return right; }

        @Override public int height() { return Math.max(left.height(), right.height()) + 1; }

        @Override
        public Set<String> vars() {
            Set<String> s = new LinkedHashSet<String>(left.vars());
            s.addAll(right.vars());
            return s;
        }

        @Override
        public Set<String> flds() {
            Set<String> s = new LinkedHashSet<String>(left.flds());
            s.addAll(right.flds());
            return s;
        }

        @Override
        public AliasExpression substitute(String oldVar, AliasExpression replacement) {
            AliasExpression newLeft = left.substitute(oldVar, replacement);
            AliasExpression newRight = right.substitute(oldVar, replacement);
            if (newLeft == null || newRight == null) return null;
            if (Math.max(newLeft.height(), newRight.height()) + 1 > MAX_HEIGHT) return null;
            return new BinOp(newLeft, newRight);
        }

        @Override public boolean equals(Object o) {
            if (!(o instanceof BinOp)) return false;
            BinOp b = (BinOp) o;
            return left.equals(b.left) && right.equals(b.right);
        }
        @Override public int hashCode() { return Objects.hash("BinOp", left, right); }
        @Override public String toString() { return "(" + left + "⊕" + right + ")"; }
    }
}
