package fr.univreunion.bcterm.clp;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.aliasing.BytecodeAliasingAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.NC;
import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthDenotation;
import fr.univreunion.bcterm.analysis.pathlength.Unchanged;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis.Ty;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis.TypeFrame;
import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLengthInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLoadInstruction;
import fr.univreunion.bcterm.bytecode.ArrayStoreInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.CatchInstruction;
import fr.univreunion.bcterm.bytecode.ConditionalOperand;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.NewArrayInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.ShrInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;

/**
 * Per-instruction path-length denotations (Def 37 of TOPLAS 2010) and their
 * sequential composition into one block relation — the {@code [[ins]]} /
 * {@code ;^PL} layer {@link PolyClpRelationBuilder} builds Def 53 clauses from.
 * Split out of {@link PolyClpRelationBuilder} (pure code motion).
 */
final class PolyDenotations {

    private PolyDenotations() {}

    // =========================================================================
    // Composition of a run of (non-call) instructions into one polyhedron
    // =========================================================================

    static PLPolyhedron compose(BasicBlock block, int n, int mIn,
            int from, int to,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals) {
        return compose(block, n, mIn, from, to, cyclicity, sharing, aliasing, typing,
                constLocals, false, java.util.Collections.<BytecodeInstruction, Integer>emptyMap());
    }

    /**
     * As {@link #compose}, with {@code divFloorPos} threaded to every instruction's
     * {@link #denot} so a constant-divisor {@code idiv} uses the tight FLOOR envelope
     * (only the dividend ≥ 0 region of the sign-split passes {@code true}), and
     * {@code fieldGhosts} mapping promoted get/putfield instructions to their ghost
     * local ({@link FieldGhostPromotion}).
     */
    static PLPolyhedron compose(BasicBlock block, int n, int mIn,
            int from, int to,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals, boolean divFloorPos,
            Map<BytecodeInstruction, Integer> fieldGhosts) {

        // -Dbcterm.prefixCompose: the emit paths ask for the SAME [0, ci) prefix of a
        // call block once per consumer (callee stack height, argument guard/binds,
        // continuation updates, composed continuation) and re-fold longer prefixes of
        // the same block from scratch at every later call index — O(calls × length)
        // seqComposes on a call-dense block, the measured giant-fragment floor of the
        // whole-jar build. Resuming the fold from a snapshot of the longest cached
        // prefix ≤ to performs the identical remaining seqCompose steps on an equal
        // operand (the fold is a deterministic left fold), so the result is
        // byte-identical. Only the from==0, truncation-envelope, ghost-free shape is
        // cached — the only shape those duplicate consumers use.
        if (PREFIX_COMPOSE && from == 0 && !divFloorPos && fieldGhosts.isEmpty()) {
            return composeCached(block, n, mIn, to, cyclicity, sharing, typing, constLocals);
        }

        TypeFrame tf = typing != null ? typing.before(block, from) : null;
        // Definite-aliasing equalities (Def 36) are NOT injected. The must-alias
        // analysis is now sound at join points (see BytecodeAliasingAnalysis: the
        // store/inc kill, so `cursor ≡ this` no longer survives `cursor = cursor.next`
        // at a loop head), so injecting them WOULD be sound. But doing so is a net
        // loss in this pipeline: it emits an l_j^i = l_k^i / s_j^i = s_k^i equality
        // for every definite alias — including the many transient `dup` stack aliases
        // — which bloats the CLP that PolyToClp's compaction works to keep small and
        // makes the affine backend time out (e.g. ListEx.main 120s), with no verdict gain on the
        // corpus. Left off pending a selective injection (loop-carried locals only).
        AliasingState al = null;
        PLPolyhedron c = identity(n, mIn, tf, al);
        int m = mIn;
        for (int i = from; i < to; i++) {
            PLPolyhedron d = denot(block, PolyClpRelationBuilder.instrAt(block, i), i, n, m, true,
                    cyclicity, sharing, typing, constLocals, divFloorPos, fieldGhosts);
            // seqCompose copies both operands, so the previous accumulator and this
            // per-instruction relation are dead afterwards: free their native backing
            // now rather than leaving a chain of them for the GC's Cleaner.
            PLPolyhedron prev = c;
            c = c.seqCompose(d);
            prev.dispose();
            d.dispose();
            m = d.getSo();
        }
        return c;
    }

    private static final boolean PREFIX_COMPOSE = Boolean.getBoolean("bcterm.prefixCompose");

    /**
     * One block's prefix-fold snapshots (cache-owned polyhedra), keyed by the
     * prefix end {@code to}, plus the exact analysis tuple they were folded under
     * (identity comparison: per-context results are distinct objects). A single
     * block is cached at a time — the emit paths drain all of one block's prefixes
     * before moving on, and per-context analyses invalidate naturally on switch.
     */
    private static final class PrefixCache {
        BasicBlock block; int n; int mIn;
        BytecodeCyclicityAnalysis.Result cyclicity;
        BytecodeSharingAnalysis.Result sharing;
        BytecodeTypeAnalysis.Result typing;
        Map<Integer, Integer> constLocals;
        final java.util.TreeMap<Integer, PLPolyhedron> poly =
                new java.util.TreeMap<Integer, PLPolyhedron>();
        final java.util.TreeMap<Integer, Integer> depth =
                new java.util.TreeMap<Integer, Integer>();
    }

    private static final ThreadLocal<PrefixCache> PREFIX = new ThreadLocal<PrefixCache>() {
        @Override protected PrefixCache initialValue() { return new PrefixCache(); }
    };

    /** {@link #compose} with a per-(block, analysis-tuple) prefix snapshot cache. */
    private static PLPolyhedron composeCached(BasicBlock block, int n, int mIn, int to,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals) {
        PrefixCache pc = PREFIX.get();
        if (pc.block != block || pc.n != n || pc.mIn != mIn || pc.cyclicity != cyclicity
                || pc.sharing != sharing || pc.typing != typing || pc.constLocals != constLocals) {
            for (PLPolyhedron p : pc.poly.values()) p.dispose();
            pc.poly.clear();
            pc.depth.clear();
            pc.block = block; pc.n = n; pc.mIn = mIn;
            pc.cyclicity = cyclicity; pc.sharing = sharing;
            pc.typing = typing; pc.constLocals = constLocals;
        }
        Map.Entry<Integer, PLPolyhedron> hit = pc.poly.floorEntry(Integer.valueOf(to));
        // Callers own the returned polyhedron (some dispose it); the cache keeps its
        // own snapshots and hands out deep copies, so ownership stays single.
        if (hit != null && hit.getKey().intValue() == to) return hit.getValue().copy();
        PLPolyhedron c;
        int m, start;
        if (hit == null) {
            TypeFrame tf = typing != null ? typing.before(block, 0) : null;
            c = identity(n, mIn, tf, null);
            m = mIn;
            start = 0;
        } else {
            c = hit.getValue().copy();
            m = pc.depth.get(hit.getKey()).intValue();
            start = hit.getKey().intValue();
        }
        for (int i = start; i < to; i++) {
            PLPolyhedron d = denot(block, PolyClpRelationBuilder.instrAt(block, i), i, n, m, true,
                    cyclicity, sharing, typing, constLocals, false,
                    java.util.Collections.<BytecodeInstruction, Integer>emptyMap());
            PLPolyhedron prev = c;
            c = c.seqCompose(d);
            prev.dispose();
            d.dispose();
            m = d.getSo();
        }
        pc.poly.put(Integer.valueOf(to), c.copy());
        pc.depth.put(Integer.valueOf(to), Integer.valueOf(m));
        return c;
    }

    /** Identity denotation over (n, m), injecting Def 36 ≥0 for reference inputs. */
    static PLPolyhedron identity(int n, int m, TypeFrame tf, AliasingState al) {
        boolean[] refL = refLocals(tf, n);
        boolean[] refS = refStack(tf, m);
        return Unchanged.of(n, m, m, java.util.Collections.<Integer>emptySet(),
                java.util.Collections.<Integer>emptySet(), refL, refS, al);
    }

    // =========================================================================
    // Per-instruction denotation dispatch (Def 37)
    // =========================================================================

    static PLPolyhedron denot(BasicBlock block, BytecodeInstruction instr,
            int idx, int n, int m, boolean valueKnown,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals) {
        return denot(block, instr, idx, n, m, valueKnown, cyclicity, sharing, typing,
                constLocals, false, java.util.Collections.<BytecodeInstruction, Integer>emptyMap());
    }

    /**
     * As {@link #denot}, with {@code divFloorPos} selecting the FLOOR division
     * envelope for a constant-divisor {@code idiv} (sound only under a dividend ≥ 0
     * guard — see the constant-divisor sign-split at the block-emission site), and
     * {@code fieldGhosts} mapping the get/putfield instructions promoted to ghost
     * locals (the field-counter abstraction, {@link FieldGhostPromotion}) to their
     * ghost slot. The default (no-flag) overload uses the truncation envelope and
     * promotes no field.
     */
    static PLPolyhedron denot(BasicBlock block, BytecodeInstruction instr,
            int idx, int n, int m, boolean valueKnown,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals, boolean divFloorPos,
            Map<BytecodeInstruction, Integer> fieldGhosts) {

        if (instr instanceof LoadInstruction) {
            int k = ((LoadInstruction) instr).getIndex();
            // Solution A — constant-fold a load of a method-global constant local
            // when it feeds ARITHMETIC: treat `iload <const-local>` as `iconst c`.
            // The constant flows into the following add/sub and the stack operand is
            // projected out by seqCompose, baking the constant into the relation
            // coefficient (lo = li - c, like iinc) WITHOUT leaving a rigid constant
            // argument that would read as a bounded measure (see
            // constantIntLocals).
            //
            // Restricted to an arithmetic-operand use (next instr is add/sub). A
            // constant used as a COMPARISON bound (e.g. the `n` of `i < n`) must NOT
            // be folded: cTI ranks an up-counter via the two-variable measure
            // `n - i`, and folding `n` to a literal removes the bound variable it
            // needs, turning a terminating loop UNKNOWN. Folding is value-correct
            // regardless; this guard is purely to preserve precision.
            if (constLocals != null && constLocals.containsKey(k)
                    && feedsArithmetic(block, idx)) {
                return PathLengthDenotation.denotConst(n, m, constLocals.get(k).intValue(),
                        false, null, null, null);
            }
            return PathLengthDenotation.denotLoad(n, m, k, null);
        }
        if (instr instanceof StoreInstruction) {
            return PathLengthDenotation.denotStore(n, m, ((StoreInstruction) instr).getIndex(), null);
        }
        if (instr instanceof ConstInstruction) {
            ConstInstruction c = (ConstInstruction) instr;
            // A free constant (float/double literal) pushes an unknown value.
            if (c.isFree()) return PathLengthDenotation.denotFreshValue(n, m, null);
            return PathLengthDenotation.denotConst(n, m, c.isNull() ? 0 : c.getIntValue(),
                    c.isNull(), null, null, null);
        }
        if (instr instanceof NewInstruction) {
            return PathLengthDenotation.denotNew(n, m, null, null, null);
        }
        if (instr instanceof DupInstruction) {
            return PathLengthDenotation.denotDup(n, m, null);
        }
        if (instr instanceof NegInstruction) {
            return PathLengthDenotation.denotNeg(n, m, null);
        }
        if (instr instanceof OpaqueUnaryInstruction) {
            // Opaque numeric conversion (fp crossing / narrowing int): result free.
            return PathLengthDenotation.denotOpaqueUnary(n, m, null);
        }
        if (instr instanceof StackShuffleInstruction) {
            int[] src = StackShuffleInstruction.outputSources(
                    ((StackShuffleInstruction) instr).getKind(), m);
            return PathLengthDenotation.denotShuffle(n, m, src, null);
        }
        if (instr instanceof CatchInstruction) {
            // Handler entry: discard the operand stack, push one fresh exception
            // reference (TOPLAS 2010 §5). Output stack depth is 1 regardless of m.
            return PathLengthDenotation.denotCatch(n, m, null);
        }
        if (instr instanceof PopInstruction) {
            return PathLengthDenotation.denotPop(n, m, ((PopInstruction) instr).getCount(), null);
        }
        if (instr instanceof AddInstruction) {
            return PathLengthDenotation.denotAdd(n, m, null);
        }
        if (instr instanceof SubInstruction) {
            return PathLengthDenotation.denotSub(n, m, null);
        }
        if (instr instanceof MulInstruction) {
            // Exact only when the top operand is a known constant c (then
            // so = c * si_{m-2}); otherwise the product is non-linear and the
            // result is left free (sound over-approximation).
            return PathLengthDenotation.denotMul(n, m, topConstOperand(block, idx, constLocals));
        }
        if (instr instanceof DivInstruction) {
            // idiv truncates toward zero: the floor bound is unsound for negative
            // dividends, so by default we pass floorDivision=false and emit the
            // sign-agnostic truncation envelope si-(c-1) <= c*so <= si+(c-1) (sound,
            // both signs). The constant-divisor sign-split asks for the tighter FLOOR
            // envelope (divFloorPos), valid because that region is guarded dividend ≥ 0.
            return PathLengthDenotation.denotDiv(n, m, topConstOperand(block, idx, constLocals), divFloorPos);
        }
        if (instr instanceof ShlInstruction) {
            // i << k = i * 2^k: multiplication by a power of two (constant shift).
            return PathLengthDenotation.denotMul(n, m, pow2(topConstOperand(block, idx, constLocals)));
        }
        if (instr instanceof ShrInstruction) {
            // i >> k = floor(i / 2^k) (arithmetic shift rounds toward -inf for ALL
            // signs): the floor bound is sound here, so pass floorDivision=true —
            // exposes the geometric decrease of while (i>0) i>>=1.
            return PathLengthDenotation.denotDiv(n, m, pow2(topConstOperand(block, idx, constLocals)), true);
        }
        if (instr instanceof OpaqueIntOpInstruction) {
            // rem / ushr / and / or / xor: result left free (denotMul with no
            // constant operand is the free pop-two/push-one relation).
            return PathLengthDenotation.denotMul(n, m, null);
        }
        if (instr instanceof IncInstruction) {
            IncInstruction inc = (IncInstruction) instr;
            return PathLengthDenotation.denotInc(n, m, inc.getIndex(), inc.getIncrement(), null);
        }
        if (instr instanceof GetFieldInstruction) {
            // Integer field promoted to a ghost local (field counter): pop the
            // receiver, push the ghost's tracked value instead of a free integer.
            Integer ghost = fieldGhosts.get(instr);
            if (ghost != null) {
                return PathLengthDenotation.denotGetfieldToGhost(n, m, ghost.intValue());
            }
            GetFieldInstruction gf = (GetFieldInstruction) instr;
            NC nc = cyclicity != null ? cyclicity.before(block, idx) : null;
            // Identify the receiver by the cyclicity analysis's OWN stack naming
            // (l/s/t value names), not by stack position — the two do not align.
            String receiver = cyclicity != null ? top(cyclicity.stackBefore(block, idx)) : null;
            // NC.contains(v) == "v is non-cyclic". Receiver might be cyclic iff
            // cyclicity is unknown OR the receiver is NOT in the non-cyclic set.
            boolean recCyclic = nc == null || receiver == null || !nc.contains(receiver);
            return PathLengthDenotation.denotGetfield(n, m, gf.isPrimitiveField(), recCyclic,
                    null, null, null);
        }
        if (instr instanceof PutFieldInstruction) {
            // Promoted integer field: store the popped value into the ghost local.
            Integer ghost = fieldGhosts.get(instr);
            if (ghost != null) {
                return PathLengthDenotation.denotPutfieldFromGhost(n, m, ghost.intValue());
            }
            return putfield(block, idx, n, m, valueKnown, cyclicity, sharing, typing);
        }
        if (instr instanceof IfEqOfTypeInstruction) {
            return PathLengthDenotation.denotIfeq(n, m, null, null, null);
        }
        if (instr instanceof IfNeOfTypeInstruction) {
            TypeFrame tf = typing != null ? typing.before(block, idx) : null;
            boolean topRef = tf != null && tf.stack(m - 1) == Ty.REF;
            ConditionalOperand op = ((IfNeOfTypeInstruction) instr).getOperand();
            // The else edge of a compare-to-zero (i ≤ 0): inject si ≤ 0 (the negated
            // guard). Always an int operand, so the bound is sound; skip if the slot
            // is somehow a reference (length ≥ 0 makes ≤ 0 pin it to 0 — avoid).
            if (op == ConditionalOperand.INT_NONPOSITIVE && !topRef) {
                return PathLengthDenotation.denotIfTopNonPositive(n, m, null, null, null);
            }
            // A non-null reference (length ≥ 1) OR a strictly-positive int guard
            // (i > 0 on this edge) gives si_{m-1} ≥ 1 — the latter ranks a
            // down-counter loop.
            boolean topGeOne = topRef || op == ConditionalOperand.INT_POSITIVE;
            return PathLengthDenotation.denotIfne(n, m, topGeOne, null, null, null);
        }
        if (instr instanceof IfCmpInstruction) {
            // pops two operands; injects the relation that holds on this edge so an
            // up-counter (i < n) ranks on n − i.
            return PathLengthDenotation.denotIfcmp(n, m, mapCmpOp(((IfCmpInstruction) instr).getOp()));
        }
        if (instr instanceof ArrayLengthInstruction) {
            return PathLengthDenotation.denotArrayLength(n, m, null, null, null);
        }
        if (instr instanceof NewArrayInstruction) {
            return PathLengthDenotation.denotNewArray(n, m,
                    ((NewArrayInstruction) instr).getDimensions(), null, null, null);
        }
        if (instr instanceof ArrayLoadInstruction) {
            return PathLengthDenotation.denotArrayLoad(n, m,
                    ((ArrayLoadInstruction) instr).isReferenceElement(), null, null, null);
        }
        if (instr instanceof ArrayStoreInstruction) {
            return PathLengthDenotation.denotArrayStore(n, m, null, null, null);
        }
        if (instr instanceof GetStaticInstruction) {
            return PathLengthDenotation.denotGetStatic(n, m,
                    ((GetStaticInstruction) instr).isPrimitive(), null, null, null);
        }
        if (instr instanceof PutStaticInstruction) {
            return PathLengthDenotation.denotPutStatic(n, m, null, null, null);
        }
        if (instr instanceof CallInstruction) {
            // A recognised trivial accessor call promoted to the field-counter ghost
            // (AccessorFieldGhostPromotion) — present in fieldGhosts. A mapped slot
            // (≥ 0): a getter reads the ghost (pop receiver, push value — same arity
            // as getfield-to-ghost), a setter writes it (pop receiver and value — same
            // arity as putfield-from-ghost). A non-mapped accessor (slot −1, e.g. the
            // accumulator a.getF()) keeps the right stack arity with a free result.
            // Reached only for accessor-call blocks routed through the call-free
            // composition (addMethodToIts's effective-call test). Any OTHER call is not
            // in the map and falls through to the legacy identity (unchanged behaviour).
            Integer ghost = fieldGhosts.get(instr);
            if (ghost != null) {
                CallInstruction call = (CallInstruction) instr;
                boolean nonVoid = !"void".equals(call.getReturnType());
                if (ghost.intValue() >= 0) {
                    return nonVoid
                            ? PathLengthDenotation.denotGetfieldToGhost(n, m, ghost.intValue())
                            : PathLengthDenotation.denotPutfieldFromGhost(n, m, ghost.intValue());
                }
                int popped = call.getActualCount();
                PLPolyhedron popRel = PathLengthDenotation.denotPop(n, m, popped, null);
                return nonVoid
                        ? popRel.seqCompose(PathLengthDenotation.denotFreshValue(n, m - popped, null))
                        : popRel;
            }
        }
        // Unknown instruction: identity (sound).
        return identity(n, m, null, null);
    }

    /** Maps a bytecode {@code if_icmp} operator to the path-length denotation's. */
    private static PathLengthDenotation.IfCmpOp mapCmpOp(IfCmpInstruction.Op op) {
        switch (op) {
            case EQ: return PathLengthDenotation.IfCmpOp.EQ;
            case NE: return PathLengthDenotation.IfCmpOp.NE;
            case LT: return PathLengthDenotation.IfCmpOp.LT;
            case LE: return PathLengthDenotation.IfCmpOp.LE;
            case GT: return PathLengthDenotation.IfCmpOp.GT;
            case GE: return PathLengthDenotation.IfCmpOp.GE;
            default: return PathLengthDenotation.IfCmpOp.NE;
        }
    }

    private static PLPolyhedron putfield(BasicBlock block, int idx, int n, int m,
            boolean valueKnown, BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing, BytecodeTypeAnalysis.Result typing) {
        TypeFrame tf = typing != null ? typing.before(block, idx) : null;
        Ty valTy = tf != null ? tf.stack(m - 1) : Ty.UNKNOWN;
        Sh sh = sharing != null ? sharing.before(block, idx) : null;

        if (valTy == Ty.INT) {
            // integer field: no heap-shape change
            return PathLengthDenotation.denotPutfield(n, m, true, false, null, null, null, null, null);
        }
        // Identify the receiver/value (and the surviving stack slots) by the
        // analyses' OWN stack value names — stack position and value name do not
        // align (see denotGetfield), so positional "s_k" names would miss that
        // e.g. the receiver IS `this`, dropping the growth on `this`. The receiver
        // is second-from-top, the value the top.
        List<String> stk = cyclicity != null ? cyclicity.stackBefore(block, idx) : null;
        String receiver = stackName(stk, m, m - 2);
        String value = stackName(stk, m, m - 1);
        // When the stored value's path length is unknown (a post-call survivor,
        // see composeTail), the growth bound li_i + si_value ≥ lo_i references a
        // free unbounded variable that would admit a spurious affine ranking; suppress it by
        // taking the no-growth branch (sound: it only drops an upper bound).
        boolean recvShareVal = !valueKnown
                || (valTy == Ty.UNKNOWN)
                || (sh != null && BytecodeSharingAnalysis.shares(sh, receiver, value));
        Set<Integer> L = new LinkedHashSet<Integer>();
        for (int j = 0; j < n; j++) {
            if (sh != null && !BytecodeSharingAnalysis.shares(sh, "l" + j, receiver)) L.add(j);
        }
        Set<Integer> S = new LinkedHashSet<Integer>();
        for (int k = 0; k < m - 2; k++) {
            if (sh != null && !BytecodeSharingAnalysis.shares(sh, stackName(stk, m, k), receiver)) S.add(k);
        }
        return PathLengthDenotation.denotPutfield(n, m, false, recvShareVal, L, S, null, null, null);
    }

    /**
     * Value name of stack position {@code pos} (0 = bottom) from the analysis's
     * stack list, aligning the list's top with position {@code m-1}; falls back to
     * the positional name {@code "s"+pos} when unavailable.
     */
    private static String stackName(List<String> stk, int m, int pos) {
        if (stk != null) {
            int i = pos + (stk.size() - m);
            if (i >= 0 && i < stk.size()) return stk.get(i);
        }
        return "s" + pos;
    }

    /** Top (last) element of the analysis's value-named stack, or null if empty. */
    private static String top(List<String> stack) {
        return (stack == null || stack.isEmpty()) ? null : stack.get(stack.size() - 1);
    }

    private static boolean[] refLocals(TypeFrame tf, int n) {
        boolean[] r = new boolean[n];
        if (tf == null) return r;
        for (int j = 0; j < n; j++) r[j] = tf.local(j) == Ty.REF;
        return r;
    }

    private static boolean[] refStack(TypeFrame tf, int m) {
        boolean[] r = new boolean[m];
        if (tf == null) return r;
        for (int k = 0; k < m; k++) r[k] = tf.stack(k) == Ty.REF;
        return r;
    }

    // =========================================================================
    // Method-global constant locals (Solution A const-folding)
    // =========================================================================

    /**
     * Detects locals that hold a <em>method-global integer constant</em>: written
     * exactly once, by an integer {@code const}-then-{@code store} in the entry
     * block, and never otherwise reassigned (no other {@code store}, no
     * {@code iinc}). Such a local equals its constant at every program point after
     * the entry.
     *
     * <p>Used to constant-fold {@code iload <const-local>} into {@code iconst c}
     * (see {@link #denot}): the constant flows into the arithmetic and the stack
     * operand is projected out by {@code seqCompose}, baking the constant into the
     * relation coefficient (e.g. {@code lo3 = li3 - 1}, like {@code iinc}'s
     * {@code -1}) WITHOUT leaving a rigid constant <em>argument</em>. The latter is
     * essential for soundness: pinning the constant as a head-argument equality
     * would present the rigid argument as a trivially-bounded measure, admitting a
     * spurious ranking of even diverging integer loops (see {@code main_count_sub_neg}).
     * Folding leaves the step argument unconstrained, so cTI finds the real counter
     * measure when the loop decreases and nothing when it diverges.
     *
     * @return local index → constant value (only definitely-constant locals)
     */
    static Map<Integer, Integer> constantIntLocals(CFG cfg, BasicBlock entry) {
        Map<Integer, Integer> value = new LinkedHashMap<Integer, Integer>();
        Map<Integer, Integer> defs = new LinkedHashMap<Integer, Integer>();
        for (BasicBlock b : cfg.getBlocks()) {
            List<BytecodeInstruction> in = b.getInstructions();
            for (int i = 0; i < in.size(); i++) {
                BytecodeInstruction ins = in.get(i);
                if (ins instanceof StoreInstruction) {
                    int k = ((StoreInstruction) ins).getIndex();
                    defs.put(k, defs.containsKey(k) ? defs.get(k) + 1 : 1);
                    if (b == entry && i > 0 && in.get(i - 1) instanceof ConstInstruction
                            && !((ConstInstruction) in.get(i - 1)).isNull()
                            && !((ConstInstruction) in.get(i - 1)).isFree()) {
                        value.put(k, ((ConstInstruction) in.get(i - 1)).getIntValue());
                    }
                } else if (ins instanceof IncInstruction) {
                    int k = ((IncInstruction) ins).getIndex();
                    defs.put(k, defs.containsKey(k) ? defs.get(k) + 1 : 1);
                }
            }
        }
        Map<Integer, Integer> result = new LinkedHashMap<Integer, Integer>();
        for (Map.Entry<Integer, Integer> e : value.entrySet()) {
            if (defs.get(e.getKey()) != null && defs.get(e.getKey()).intValue() == 1) {
                result.put(e.getKey(), e.getValue());
            }
        }
        return result;
    }

    /**
     * True iff the instruction right after {@code idx} in {@code block} is an
     * integer {@code add}/{@code sub} — i.e. the value just loaded is consumed as
     * an arithmetic operand. Used to fold a constant local only when it feeds
     * arithmetic (the loop step), never when it is a comparison bound.
     */
    private static boolean feedsArithmetic(BasicBlock block, int idx) {
        List<BytecodeInstruction> in = block.getInstructions();
        if (idx + 1 >= in.size()) return false;
        BytecodeInstruction next = in.get(idx + 1);
        return next instanceof AddInstruction || next instanceof SubInstruction;
    }

    /**
     * The constant value of the TOP operand of an arithmetic instruction at
     * {@code idx} — i.e. the value pushed by the immediately preceding instruction
     * — when that operand is a compile-time integer constant (an {@code iconst} or
     * a method-global constant local), else {@code null}. Used by {@code mul}/
     * {@code div} to recover a linear relation: {@code i * c}, {@code i / c} are
     * linear when {@code c} is constant, non-linear otherwise. For {@code div} the
     * top operand is the divisor (Java pushes {@code i} then {@code c} for
     * {@code i / c}), so this is exactly the constant we need.
     */
    static Integer topConstOperand(BasicBlock block, int idx,
            Map<Integer, Integer> constLocals) {
        if (idx == 0) return null;
        BytecodeInstruction prev = block.getInstructions().get(idx - 1);
        if (prev instanceof ConstInstruction) {
            ConstInstruction c = (ConstInstruction) prev;
            return (c.isNull() || c.isFree()) ? null : Integer.valueOf(c.getIntValue());
        }
        if (prev instanceof LoadInstruction) {
            int k = ((LoadInstruction) prev).getIndex();
            if (constLocals != null && constLocals.containsKey(k)) return constLocals.get(k);
            // Block-local reaching constant: a method-global constant misses the loop
            // body's own `y = 2` (it is not a single-def entry-block constant), yet the
            // divisor IS a compile-time constant at this site if the last write to slot
            // k earlier in THIS straight-line block is `iconst c; istore k` with no
            // intervening redefinition. Recovering it turns `x / y` (y=2 in-loop) into a
            // constant-divisor div the envelope can rank.
            return blockLocalConstStore(block, idx - 1, k);
        }
        return null;
    }

    /** {@code 2^k} for a constant shift amount {@code k} in {@code [0,30]}, else
     *  {@code null} (non-constant or out-of-range shift → non-linear, left free). */
    private static Integer pow2(Integer k) {
        if (k == null || k.intValue() < 0 || k.intValue() > 30) return null;
        return Integer.valueOf(1 << k.intValue());
    }

    /**
     * The compile-time value of slot {@code k} at instruction {@code at} when the
     * nearest preceding definition of {@code k} in the same block is a constant store
     * ({@code iconst c; istore k}), else {@code null}. Scans straight-line backward;
     * stops at the first definition of {@code k} (a non-constant store or an iinc
     * means the value is not a known constant here).
     */
    private static Integer blockLocalConstStore(BasicBlock block, int at, int k) {
        List<BytecodeInstruction> in = block.getInstructions();
        for (int i = at - 1; i >= 0; i--) {
            BytecodeInstruction ins = in.get(i);
            if (ins instanceof IncInstruction && ((IncInstruction) ins).getIndex() == k) {
                return null;                       // k mutated by iinc — not constant
            }
            if (ins instanceof StoreInstruction && ((StoreInstruction) ins).getIndex() == k) {
                if (i > 0 && in.get(i - 1) instanceof ConstInstruction) {
                    ConstInstruction c = (ConstInstruction) in.get(i - 1);
                    return (c.isNull() || c.isFree()) ? null : Integer.valueOf(c.getIntValue());
                }
                return null;                       // last def of k is not a constant
            }
        }
        return null;
    }
}
