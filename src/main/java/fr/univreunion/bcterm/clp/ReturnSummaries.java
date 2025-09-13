package fr.univreunion.bcterm.clp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.pathlength.ExtendPL;
import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTarget;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTargetResolver;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Def 50/51 polyhedral callee return summaries (Spoto-Mesnard-Payet TOPLAS 2010,
 * pp.41-42). Computes, per {@code (method, call context)}, the relation between
 * the method's input path lengths and the path length of its returned value, as
 * a single {@link PLPolyhedron} {@code PL_{argc, 0 → 0, 1}} ({@code so0} = the
 * returned value's path length).
 *
 * <p>The summary of a method is the least fixpoint of a forward path-length
 * analysis of its body: each block's transfer composes the per-instruction
 * denotations (Def 37, via {@link PolyClpRelationBuilder#denot}) for non-call
 * instructions and {@code extend^PL} ({@link ExtendPL}, Def 44) with the current
 * callee summary for calls; control-flow joins use convex hull and loop heads use
 * widening (Bagnara 2005). An outer fixpoint over the {@code (method, context)}
 * call graph, again with widening, resolves (mutual) recursion. Void methods have
 * the trivial {@code ⊤} summary (no result); non-void methods start at {@code ⊥}
 * and grow.
 *
 * <p>The result is keyed by the callee predicate functor ({@code m_<name><suffix>})
 * so {@link PolyClpRelationBuilder} can look the summary up directly at a call
 * site (the resolver yields exactly that functor) and inject
 * {@code RET ≤ summary(actual inputs)} on the complete-call clause. This supplies
 * the inductive return bound cTI cannot derive across a recursive callee — the
 * missing piece that lets a caller traversing a recursive call's result (e.g.
 * {@code tail.reverse().append(…)}) be ranked.
 *
 * <p>Soundness: every transfer over-approximates the concrete path-length
 * semantics and the fixpoint uses widening, so each summary over-approximates the
 * true input→return relation; injecting its (valid) constraints can only remove
 * spurious models. The computation is defensive — any failure for a method leaves
 * its summary at {@code ⊤}/{@code ⊥}, which the builder declines to inject.
 */
public final class ReturnSummaries {

    private ReturnSummaries() {}

    private static final int MAX_OUTER = 40;
    private static final int MAX_INNER = 400;

    /** One {@code (method, context)} analysis unit with its precomputed data. */
    private static final class Unit {
        final Method method;
        final String functor;
        final int argc;
        final int n;
        final boolean nonVoid;
        final BytecodeCyclicityAnalysis.Result cyclicity;
        final BytecodeSharingAnalysis.Result sharing;
        final BytecodeTypeAnalysis.Result typing;
        final BasicBlock entry;
        final Map<BasicBlock, Integer> stackAt;
        final Set<BasicBlock> loopHeads;

        Unit(Method method, String functor, int argc, int n, boolean nonVoid,
                BytecodeCyclicityAnalysis.Result cyclicity,
                BytecodeSharingAnalysis.Result sharing,
                BytecodeTypeAnalysis.Result typing,
                BasicBlock entry, Map<BasicBlock, Integer> stackAt,
                Set<BasicBlock> loopHeads) {
            this.method = method; this.functor = functor; this.argc = argc; this.n = n;
            this.nonVoid = nonVoid; this.cyclicity = cyclicity; this.sharing = sharing;
            this.typing = typing; this.entry = entry; this.stackAt = stackAt;
            this.loopHeads = loopHeads;
        }
    }

    /**
     * Computes the return summaries for every {@code (method, context)} pair.
     *
     * @return functor → summary {@code PL_{argc,0→0,so_c}} (so_c = 1 non-void, 0 void)
     */
    public static Map<String, PLPolyhedron> compute(Program program,
            Map<Method, Integer> initLocals, CyclicityEffects.Summary cycEffects,
            Map<Method, Set<ClpPlContext>> contexts, CallTargetResolver resolver) {

        List<Unit> units = new ArrayList<Unit>();
        Map<String, PLPolyhedron> table = new LinkedHashMap<String, PLPolyhedron>();

        for (Map.Entry<Method, Set<ClpPlContext>> e : contexts.entrySet()) {
            Method method = e.getKey();
            Integer argcI = initLocals.get(method);
            if (argcI == null) continue;
            int argc = argcI.intValue();
            boolean nonVoid = !"void".equals(method.getOutputType());
            int soc = nonVoid ? 1 : 0;
            for (ClpPlContext context : e.getValue()) {
                String functor = "m_"
                        + ClpPlRelationBuilder.sanitizeMethodName(method.getName())
                        + context.suffix();
                // void summary is the final ⊤ (no return value); non-void starts ⊥.
                table.put(functor, nonVoid
                        ? PLPolyhedron.bottom(argc, 0, 0, 1)
                        : PLPolyhedron.top(argc, 0, 0, 0));
                if (!nonVoid) continue;
                Unit unit = buildUnit(program, method, argc, context, cycEffects,
                        functor, resolver);
                if (unit != null) units.add(unit);
            }
        }

        // Outer fixpoint over the call graph with widening.
        for (int round = 0; round < MAX_OUTER; round++) {
            boolean changed = false;
            for (Unit unit : units) {
                PLPolyhedron old = table.get(unit.functor);
                PLPolyhedron next;
                try {
                    PLPolyhedron computed = unitSummary(unit, table, resolver);
                    PLPolyhedron joined = old.join(computed);
                    next = old.widen(joined);
                } catch (RuntimeException ex) {
                    next = old;   // defensive: keep previous (⊥ never injected)
                }
                if (!next.leq(old)) {     // strictly grew
                    table.put(unit.functor, next);
                    changed = true;
                }
            }
            if (!changed) break;
        }
        return table;
    }

    // =========================================================================
    // Per-unit forward path-length fixpoint
    // =========================================================================

    private static Unit buildUnit(Program program, Method method, int argc,
            ClpPlContext context, CyclicityEffects.Summary cycEffects,
            String functor, CallTargetResolver resolver) {
        try {
            CFG cfg = method.getCfg();
            BasicBlock entry = method.getStartBlock() != null
                    ? method.getStartBlock() : (cfg.getBlocks().isEmpty() ? null : cfg.getBlocks().get(0));
            if (entry == null) return null;
            int n = PolyClpRelationBuilder.maxLocals(method, argc);
            BytecodeSharingAnalysis.Result sharing = BytecodeSharingAnalysis.analyze(
                    method, argc, maySharePairs(argc, context));
            BytecodeCyclicityAnalysis.Result cyclicity = BytecodeCyclicityAnalysis.analyze(
                    method, argc, context.nonCyclicInputs(), sharing, cycEffects);
            BytecodeTypeAnalysis.Result typing = BytecodeTypeAnalysis.analyze(method, argc);
            Map<BasicBlock, Integer> stackAt = PolyClpRelationBuilder.stackDepths(cfg, entry);
            Set<BasicBlock> loopHeads = PolyClpRelationBuilder.blocksOnCycle(cfg);
            return new Unit(method, functor, argc, n, true, cyclicity, sharing, typing,
                    entry, stackAt, loopHeads);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Forward fixpoint over the method body → summary {@code PL_{argc,0→0,1}}. */
    private static PLPolyhedron unitSummary(Unit u, Map<String, PLPolyhedron> table,
            CallTargetResolver resolver) {
        CFG cfg = u.method.getCfg();
        Map<BasicBlock, PLPolyhedron> in = new LinkedHashMap<BasicBlock, PLPolyhedron>();
        in.put(u.entry, PLPolyhedron.entryRelation(u.argc, u.n));

        Deque<BasicBlock> wl = new ArrayDeque<BasicBlock>();
        wl.add(u.entry);
        int guard = 0;
        while (!wl.isEmpty() && guard++ < MAX_INNER) {
            BasicBlock b = wl.poll();
            PLPolyhedron inB = in.get(b);
            if (inB == null || u.stackAt.get(b) == null) continue;
            PLPolyhedron outB = applyBlock(u, b, inB, table, resolver);
            for (BasicBlock s : cfg.successorsOf(b)) {
                if (u.stackAt.get(s) == null) continue;
                PLPolyhedron prev = in.get(s);
                PLPolyhedron merged;
                if (prev == null) {
                    merged = outB;
                } else if (u.loopHeads.contains(s)) {
                    merged = prev.widen(prev.join(outB));
                } else {
                    merged = prev.join(outB);
                }
                if (prev == null || !merged.leq(prev)) {
                    in.put(s, merged);
                    if (!wl.contains(s)) wl.add(s);
                }
            }
        }

        // Summary = join over exit blocks of (input → returned value's length).
        PLPolyhedron summary = PLPolyhedron.bottom(u.argc, 0, 0, 1);
        for (BasicBlock b : cfg.getBlocks()) {
            if (!cfg.successorsOf(b).isEmpty()) continue;   // not an exit
            PLPolyhedron inB = in.get(b);
            if (inB == null) continue;
            PLPolyhedron outB = applyBlock(u, b, inB, table, resolver);
            int mExit = outB.getSo();
            if (mExit >= 1) summary = summary.join(outB.projectToReturn(mExit - 1));
        }
        return summary;
    }

    /** Block transfer: compose denotations and {@code extend^PL} calls onto {@code state}. */
    private static PLPolyhedron applyBlock(Unit u, BasicBlock b, PLPolyhedron state,
            Map<String, PLPolyhedron> table, CallTargetResolver resolver) {
        int m = state.getSo();
        List<BytecodeInstruction> instrs = b.getInstructions();
        for (int i = 0; i < instrs.size(); i++) {
            BytecodeInstruction instr = instrs.get(i);
            if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                int p = call.getParameterCount();
                int x = m - (p + 1);
                if (x < 0) return state;   // malformed frame: bail (sound: stops here)
                boolean cNonVoid = !"void".equals(call.getReturnType());
                int csc = cNonVoid ? 1 : 0;

                List<String> resolverArgs = new ArrayList<String>();
                for (int k = 0; k <= p; k++) resolverArgs.add("S" + (x + k));
                CallTarget target = resolver.resolve(u.method, call, resolverArgs,
                        u.cyclicity.before(b, i), u.sharing.before(b, i));

                PLPolyhedron calleeSum = table.get(target.methodFunctor);
                PLPolyhedron feed;
                if (calleeSum != null && calleeSum.getLi() == p + 1 && calleeSum.getSo() == csc) {
                    feed = calleeSum;     // matching summary (possibly ⊥ if unanalysed)
                } else {
                    feed = PLPolyhedron.top(p + 1, 0, 0, csc);   // unknown callee: conservative
                }
                PLPolyhedron callT = ExtendPL.of(u.n, x, p, feed);
                state = state.seqCompose(callT);
                m = x + csc;
            } else {
                PLPolyhedron d = PolyClpRelationBuilder.denot(b, instr, i, u.n, m, true,
                        u.cyclicity, u.sharing, u.typing);
                state = state.seqCompose(d);
                m = d.getSo();
            }
        }
        return state;
    }

    // =========================================================================
    // Helpers (mirrors of the exporter's per-context analysis setup)
    // =========================================================================

    /** May-share seed: all input-local pairs except those the context proves disjoint. */
    private static Set<Long> maySharePairs(int argc, ClpPlContext context) {
        Set<Long> may = new LinkedHashSet<Long>();
        for (int i = 0; i < argc; i++) {
            for (int j = i + 1; j < argc; j++) {
                if (!context.disjoint(i, j)) may.add(Long.valueOf(ClpPlContext.pairKey(i, j)));
            }
        }
        return may;
    }
}
