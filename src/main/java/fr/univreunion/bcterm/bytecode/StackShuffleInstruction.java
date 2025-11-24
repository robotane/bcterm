package fr.univreunion.bcterm.bytecode;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * An element-level operand-stack shuffle: {@code swap} and the
 * dup-with-burial family ({@code dup_x1}, {@code dup_x2}, {@code dup2},
 * {@code dup2_x1}, {@code dup2_x2}). Plain {@code dup} stays {@link DupInstruction}.
 *
 * <p>The JVM forms of {@code dup2}/{@code dup_x2}/{@code dup2_x1}/{@code dup2_x2}
 * are ambiguous on category-2 (long/double) operands — e.g. {@code dup2}
 * duplicates either two category-1 values or one category-2 value. That ambiguity
 * is resolved once, at class-loading time, from the verifier frame sizes (see
 * {@code ClassFileImporter}): a category-2 value collapses to a single element
 * (so {@code dup2} of a {@code long} becomes a plain {@code dup}, {@code dup_x2}
 * over a {@code long} becomes {@code dup_x1}, …). Every value is then one element
 * in the abstract stack, and a shuffle is a pure element permutation independent
 * of operand width.
 *
 * <p>Each kind is fully described by {@link #outputSources(Kind, int)}: for an
 * input stack of depth {@code m} (index 0 = bottom, {@code m-1} = top), it returns
 * for every output position the input index it copies. The duplicating kinds
 * reuse a source index — that shared identity is exactly what makes the duplicate
 * alias/share with the original in the downstream analyses.
 */
public final class StackShuffleInstruction extends BytecodeInstruction {

    /** The shuffle kinds, each tagged with its net stack-depth change. */
    public enum Kind {
        /** {@code …,v2,v1 -> …,v1,v2}. */
        SWAP(0, 2),
        /** {@code …,v2,v1 -> …,v1,v2,v1}. */
        DUP_X1(1, 2),
        /** {@code …,v3,v2,v1 -> …,v1,v3,v2,v1}. */
        DUP_X2(1, 3),
        /** {@code …,v2,v1 -> …,v2,v1,v2,v1}. */
        DUP2(2, 2),
        /** {@code …,v3,v2,v1 -> …,v2,v1,v3,v2,v1}. */
        DUP2_X1(2, 3),
        /** {@code …,v4,v3,v2,v1 -> …,v2,v1,v4,v3,v2,v1}. */
        DUP2_X2(2, 4);

        /** Net change in stack depth (number of elements). */
        final int delta;
        /** Minimum input depth the shuffle reads. */
        final int need;

        Kind(int delta, int need) {
            this.delta = delta;
            this.need = need;
        }
    }

    private final Kind kind;

    public StackShuffleInstruction(Kind kind) {
        this.kind = kind;
    }

    public Kind getKind() {
        return kind;
    }

    /** Net change in stack depth (+0 for swap, +1/+2 for the dups). */
    public int stackDelta() {
        return kind.delta;
    }

    /**
     * For an input stack of depth {@code m} (0 = bottom, {@code m-1} = top), the
     * source input index of each output position (output length = {@code m + delta}).
     * A returned {@code -1} marks a position with no in-range source (only on a
     * malformed under-deep stack — valid bytecode never underflows).
     */
    public static int[] outputSources(Kind kind, int m) {
        int len = m + kind.delta;
        int[] s = new int[len];
        for (int i = 0; i < len; i++) {
            s[i] = i < m ? i : -1;   // identity for the surviving prefix; new slots filled below
        }
        switch (kind) {
            case SWAP:
                set(s, m - 2, m - 1); set(s, m - 1, m - 2);
                break;
            case DUP_X1:
                set(s, m - 2, m - 1); set(s, m - 1, m - 2); set(s, m, m - 1);
                break;
            case DUP_X2:
                set(s, m - 3, m - 1); set(s, m - 2, m - 3); set(s, m - 1, m - 2); set(s, m, m - 1);
                break;
            case DUP2:
                set(s, m, m - 2); set(s, m + 1, m - 1);
                break;
            case DUP2_X1:
                set(s, m - 3, m - 2); set(s, m - 2, m - 1); set(s, m - 1, m - 3);
                set(s, m, m - 2); set(s, m + 1, m - 1);
                break;
            case DUP2_X2:
                set(s, m - 4, m - 2); set(s, m - 3, m - 1); set(s, m - 2, m - 4); set(s, m - 1, m - 3);
                set(s, m, m - 2); set(s, m + 1, m - 1);
                break;
        }
        return s;
    }

    /** Writes {@code val} at {@code idx} only when {@code idx} is in range (defensive). */
    private static void set(int[] s, int idx, int val) {
        if (idx >= 0 && idx < s.length) s[idx] = val;
    }

    /**
     * Applies this shuffle's element permutation to a {@code Deque<T>} stack in
     * place (top = {@code peekLast}), generic over the per-analysis element type
     * (value-id {@code String}, type {@code Ty}, non-null {@code Boolean},
     * reach-set …). A source position that underflows the stack draws a
     * {@code fresh} element (defensive; valid bytecode never underflows). Each
     * placed element is passed through {@code copy} — identity for immutable
     * elements, a deep copy for mutable ones (e.g. a reach-{@code Set}) so a
     * duplicate does not alias its source's container.
     */
    public static <T> void apply(Kind kind, Deque<T> stack, Supplier<T> fresh, UnaryOperator<T> copy) {
        int m = stack.size();
        int[] src = outputSources(kind, m);
        List<T> in = new ArrayList<>(stack);           // index 0 = bottom … m-1 = top
        List<T> out = new ArrayList<>(src.length);
        for (int j : src) {
            out.add((j >= 0 && j < in.size()) ? copy.apply(in.get(j)) : fresh.get());
        }
        stack.clear();
        for (T v : out) stack.addLast(v);
    }

    /** Element permutation with identity copy — for immutable element types. */
    public static <T> void apply(Kind kind, Deque<T> stack, Supplier<T> fresh) {
        apply(kind, stack, fresh, UnaryOperator.identity());
    }

    @Override
    public String toString() {
        switch (kind) {
            case SWAP:     return "swap";
            case DUP_X1:   return "dup_x1";
            case DUP_X2:   return "dup_x2";
            case DUP2:     return "dup2";
            case DUP2_X1:  return "dup2_x1";
            case DUP2_X2:  return "dup2_x2";
            default:       return "shuffle";
        }
    }
}
