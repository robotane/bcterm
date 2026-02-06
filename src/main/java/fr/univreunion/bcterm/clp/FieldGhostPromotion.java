package fr.univreunion.bcterm.clp;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.ShrInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;

/**
 * Promotes an integer instance field used as a loop counter to a synthetic "ghost"
 * local, so the ITS abstraction tracks the field's value as a state dimension. A
 * loop like {@code while (i < n) i++} on a field {@code i} is otherwise unrankable:
 * {@code getfield i} yields a free integer and {@code putfield i} updates nothing
 * tracked, so the back-edge carries no decrease (costa09-example_3/5, Family B).
 *
 * <p>Once promoted, {@code getfield i} reads the ghost local and {@code putfield i}
 * writes it (see {@code PathLengthDenotation.denotGetfieldToGhost} /
 * {@code denotPutfieldFromGhost}), turning the field counter into an ordinary
 * integer local the ranker handles.
 *
 * <p><b>Soundness gate.</b> The ghost mirrors only the field writes this method
 * performs through {@code this}; a write through ANY other reference would be
 * invisible to the ghost and could make a non-terminating loop look terminating
 * (costa09-example_5: {@code while (i<n){ i++; x.i--; }} diverges when {@code x}
 * aliases {@code this}). Promotion therefore requires, conservatively:
 * <ul>
 *   <li>the method is non-static (it has a {@code this});</li>
 *   <li>the method contains no calls (a callee could write the field through an
 *       alias — deferred; covers the no-call counter loops);</li>
 *   <li><b>every</b> access to the field matches a {@code this}-rooted bytecode
 *       idiom: a read {@code aload_0[; dup]; getfield f}, or the read-modify-write
 *       {@code aload_0; dup; getfield f; <push>; <int binop>; putfield f}.</li>
 * </ul>
 * Any field access not matching a {@code this}-rooted idiom (e.g. {@code x.i}, where
 * {@code x} is {@code aload_2}) disqualifies the field — the loop stays soundly
 * UNKNOWN. Idiom matching is fixed-window and needs no stack-depth reasoning, so it
 * is robust to category-2 (long/double) slots the {@code Load}/{@code Store}
 * instructions do not distinguish.
 */
public final class FieldGhostPromotion {

    /** The promotion result: which field accesses become ghost reads/writes. */
    public static final class Result {
        /** get/putfield instruction (identity) → its ghost local slot. */
        public final Map<BytecodeInstruction, Integer> ghostAccess;
        /** Number of ghost locals appended above the real locals. */
        public final int ghostCount;

        Result(Map<BytecodeInstruction, Integer> ghostAccess, int ghostCount) {
            this.ghostAccess = ghostAccess;
            this.ghostCount = ghostCount;
        }

        public boolean isEmpty() { return ghostCount == 0; }
    }

    private static final Result EMPTY =
            new Result(new IdentityHashMap<BytecodeInstruction, Integer>(), 0);

    private FieldGhostPromotion() {}

    /**
     * Computes the promotable integer fields of {@code method} and assigns each a
     * ghost local slot starting at {@code firstGhostSlot} (= the method's real local
     * count). Returns {@link #EMPTY} when nothing is promotable.
     */
    public static Result analyze(Method method, int firstGhostSlot) {
        if (method == null || method.isStatic()) return EMPTY;
        List<BasicBlock> blocks = method.getCfg() != null ? method.getCfg().getBlocks() : null;
        if (blocks == null || blocks.isEmpty()) return EMPTY;

        // A call may write the field through an alias the ghost cannot see — bail.
        for (BasicBlock b : blocks) {
            for (BytecodeInstruction in : b.getInstructions()) {
                if (in instanceof CallInstruction) return EMPTY;
            }
        }

        // Per field name: collect all accesses, and whether every one is this-rooted.
        // A field stays a candidate only while every access matches a this-idiom.
        Map<String, Boolean> candidate = new LinkedHashMap<String, Boolean>();
        Map<String, List<BytecodeInstruction>> accesses =
                new LinkedHashMap<String, List<BytecodeInstruction>>();
        for (BasicBlock b : blocks) {
            List<BytecodeInstruction> in = b.getInstructions();
            for (int k = 0; k < in.size(); k++) {
                BytecodeInstruction ins = in.get(k);
                String f = fieldOf(ins);
                if (f == null) continue;                       // not an int-field access
                boolean rooted = (ins instanceof GetFieldInstruction)
                        ? isThisRead(in, k, f)
                        : isThisWrite(in, k, f);
                Boolean prev = candidate.get(f);
                candidate.put(f, (prev == null ? Boolean.TRUE : prev) && rooted);
                accesses.computeIfAbsent(f, x -> new ArrayList<BytecodeInstruction>()).add(ins);
            }
        }

        // Assign ghost slots to the surviving candidates, deterministically by name.
        Map<BytecodeInstruction, Integer> ghostAccess =
                new IdentityHashMap<BytecodeInstruction, Integer>();
        int slot = firstGhostSlot;
        int count = 0;
        for (Map.Entry<String, Boolean> e : new TreeMap<String, Boolean>(candidate).entrySet()) {
            if (!Boolean.TRUE.equals(e.getValue())) continue;  // some access not this-rooted
            for (BytecodeInstruction acc : accesses.get(e.getKey())) ghostAccess.put(acc, slot);
            slot++;
            count++;
        }
        return count == 0 ? EMPTY : new Result(ghostAccess, count);
    }

    /** The primitive-int field name a get/putfield reads/writes, or {@code null}. */
    private static String fieldOf(BytecodeInstruction ins) {
        if (ins instanceof GetFieldInstruction) {
            GetFieldInstruction g = (GetFieldInstruction) ins;
            return g.isPrimitiveField() ? g.getFieldName() : null;
        }
        if (ins instanceof PutFieldInstruction) {
            return ((PutFieldInstruction) ins).getFieldName();
        }
        return null;
    }

    /** {@code aload_0} (this) at the given index of a block's instruction list. */
    private static boolean isAloadThis(List<BytecodeInstruction> in, int idx) {
        return idx >= 0 && in.get(idx) instanceof LoadInstruction
                && ((LoadInstruction) in.get(idx)).getIndex() == 0;
    }

    /**
     * A {@code getfield f} is a {@code this}-read iff its receiver was just pushed by
     * {@code aload_0} — either {@code aload_0; getfield f} (plain read) or the dup'd
     * receiver of an RMW {@code aload_0; dup; getfield f}.
     */
    private static boolean isThisRead(List<BytecodeInstruction> in, int k, String f) {
        if (isAloadThis(in, k - 1)) return true;
        return k >= 2 && in.get(k - 1) instanceof DupInstruction && isAloadThis(in, k - 2);
    }

    /**
     * A {@code putfield f} is a {@code this}-write iff it ends the read-modify-write
     * window {@code aload_0; dup; getfield f; <push>; <int binop>; putfield f}: the
     * dup'd {@code this} is the receiver and the stored value is {@code f ∘ operand}.
     * The fixed shape makes the receiver provably {@code this} without stack counting.
     */
    private static boolean isThisWrite(List<BytecodeInstruction> in, int k, String f) {
        if (k < 5) return false;
        return isAloadThis(in, k - 5)
                && in.get(k - 4) instanceof DupInstruction
                && in.get(k - 3) instanceof GetFieldInstruction
                && f.equals(((GetFieldInstruction) in.get(k - 3)).getFieldName())
                && isPush(in.get(k - 2))
                && isIntBinOp(in.get(k - 1));
    }

    /** A single value-pushing operand (constant or local load). */
    private static boolean isPush(BytecodeInstruction ins) {
        return ins instanceof ConstInstruction || ins instanceof LoadInstruction;
    }

    /** An integer binary operator consuming the field value and the operand. */
    private static boolean isIntBinOp(BytecodeInstruction ins) {
        return ins instanceof AddInstruction || ins instanceof SubInstruction
                || ins instanceof MulInstruction || ins instanceof DivInstruction
                || ins instanceof ShlInstruction || ins instanceof ShrInstruction;
    }
}
