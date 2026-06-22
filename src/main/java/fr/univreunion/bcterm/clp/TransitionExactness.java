package fr.univreunion.bcterm.clp;

import java.util.List;
import java.util.Map;

import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;
import fr.univreunion.bcterm.program.BasicBlock;

/**
 * Per-transition faithfulness of the path-length abstraction, used by the
 * non-termination realizability check ({@code NonTermRealizability}).
 *
 * <p>The path-length front-end <em>over-approximates</em> the program: for every
 * concrete step {@code c -> c'} the ITS has {@code α(c) -> α(c')}, but the ITS may
 * also contain extra tuples with no concrete witness (introduced by havoc, a free
 * primitive {@code getfield}/{@code getstatic}, the truncation/floor division
 * envelope, {@code extend^PL}, …). An infinite ITS run is therefore only a sound
 * proof of program non-termination when it uses no such extra tuple — i.e. when
 * every transition on the recurrent witness (stem + cycle) is {@link #EXACT}: its
 * relation is exactly {@code α ∘ (concrete step)} and functional (tight), not an
 * over-approximation.
 *
 * <p>{@link #EXACT} mirrors, one-to-one, the tight branches of
 * {@link PolyDenotations#denot}. Everything else — and anything unrecognised — is
 * {@link #LOSSY}: the bias is deliberately conservative (a LOSSY tag can only cost
 * a provable non-termination, never admit an unsound one). A block relation is
 * EXACT iff <em>every</em> instruction composing it is EXACT.
 *
 * <p>Integer arithmetic ({@code iinc}/{@code iadd}/{@code isub}/{@code imul}-by-const)
 * is EXACT in ℤ but the JVM wraps {@code int} at 32 bits; the realizability check
 * pairs EXACT with a <em>stationarity</em> test on the recurrent cycle (net delta 0
 * per live dimension, so no value ever leaves the {@code int} range), which is what
 * makes the ℤ relation coincide with the wrapping concrete step on the witness run.
 * Stationarity is decided there, from RaTI's determinised loop step; this class only
 * classifies structural exactness.
 */
public final class TransitionExactness {

    private TransitionExactness() {}

    public enum Exactness { EXACT, LOSSY }

    /**
     * Exactness of the block relation for {@code block[from, to)} — EXACT iff every
     * instruction in the range denotes tightly (see class doc).
     *
     * @param constLocals method-global constant locals (as used by the denotation
     *        dispatch to recover a constant {@code imul}/{@code ishl} operand)
     * @param fieldGhosts get/put/accessor instructions promoted to a field-counter
     *        ghost local (exactly tracked); see {@code FieldGhostPromotion}
     */
    public static Exactness ofBlock(BasicBlock block, int from, int to,
            Map<Integer, Integer> constLocals,
            Map<BytecodeInstruction, Integer> fieldGhosts) {
        List<BytecodeInstruction> instrs = block.getInstructions();
        for (int i = from; i < to && i < instrs.size(); i++) {
            if (!isExact(instrs.get(i), block, i, constLocals, fieldGhosts)) {
                return Exactness.LOSSY;
            }
        }
        return Exactness.EXACT;
    }

    /**
     * Whether a single instruction denotes tightly. Kept in lock-step with the
     * dispatch in {@link PolyDenotations#denot}: a change there that turns a tight
     * branch over-approximating (or vice versa) must be reflected here.
     */
    public static boolean isExact(BytecodeInstruction instr, BasicBlock block, int idx,
            Map<Integer, Integer> constLocals,
            Map<BytecodeInstruction, Integer> fieldGhosts) {

        // Stack/local data movement and integer counter arithmetic: exact in ℤ
        // (wrap handled by the stationarity clause of the realizability check).
        if (instr instanceof LoadInstruction) return true;
        if (instr instanceof StoreInstruction) return true;
        if (instr instanceof DupInstruction) return true;
        if (instr instanceof StackShuffleInstruction) return true;
        if (instr instanceof PopInstruction) return true;
        if (instr instanceof AddInstruction) return true;
        if (instr instanceof SubInstruction) return true;
        if (instr instanceof NegInstruction) return true;
        if (instr instanceof IncInstruction) return true;

        // Guards inject the (negated) edge condition faithfully — no over-approximation.
        if (instr instanceof IfEqOfTypeInstruction) return true;
        if (instr instanceof IfNeOfTypeInstruction) return true;
        if (instr instanceof IfCmpInstruction) return true;

        // A non-free constant push is exact; a free (fp) literal is not.
        if (instr instanceof ConstInstruction) return !((ConstInstruction) instr).isFree();

        // imul / ishl are exact ONLY with a known constant operand (so = c·si);
        // otherwise the product is non-linear and the result is left free.
        // (idiv/ishr use a range envelope — never functional — so they are LOSSY.)
        if (instr instanceof MulInstruction) {
            return PolyDenotations.topConstOperand(block, idx, constLocals) != null;
        }
        if (instr instanceof ShlInstruction) {
            return PolyDenotations.topConstOperand(block, idx, constLocals) != null;
        }

        // Integer field / trivial accessor promoted to a ghost local is tracked
        // exactly; a non-promoted field read is a free integer (LOSSY). A ghost slot
        // is always ≥ 0 for get/putfield; a call mapped to slot −1 (non-counter
        // accessor) yields a free result and is LOSSY.
        if (instr instanceof GetFieldInstruction) return fieldGhosts.get(instr) != null;
        if (instr instanceof PutFieldInstruction) return fieldGhosts.get(instr) != null;
        if (instr instanceof CallInstruction) {
            Integer g = fieldGhosts.get(instr);
            return g != null && g.intValue() >= 0;
        }

        // Everything else — freshValue, opaque unary/int ops, div, getstatic/putstatic,
        // arrays, new, catch, and any unrecognised instruction (dispatched to a sound
        // identity that silently drops its real effect) — is an over-approximation.
        return false;
    }
}
