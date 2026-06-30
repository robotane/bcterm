package fr.univreunion.bcterm.analysis.cyclicity;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLengthInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLoadInstruction;
import fr.univreunion.bcterm.bytecode.ArrayStoreInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.JdkCallEffects;
import fr.univreunion.bcterm.bytecode.NewArrayInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.ShrInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
import fr.univreunion.bcterm.bytecode.CatchInstruction;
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
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Interprocedural "cyclicity effect" summary for precise call handling in
 * {@link BytecodeCyclicityAnalysis}. For each method it computes, by a
 * <em>reaches-parameter</em> abstraction (each value is tagged with the entry
 * parameters whose heap structure it may reach):
 *
 * <ul>
 *   <li>{@link Summary#mutated} — parameters the method may turn cyclic (the
 *       only arguments a call to it can make cyclic). A {@code putfield} mutates
 *       every parameter its receiver reaches; a call propagates the callee's
 *       mutated parameters back through the matching actuals.</li>
 *   <li>{@link Summary#returnReaches} — parameters the method's return value may
 *       reach. Since methods build their results from freshly allocated nodes,
 *       a returned value is acyclic exactly when the parameters it reaches are
 *       acyclic at the call site; this lets a chained call such as
 *       {@code tail.reverse().append(…)} stay in the acyclic context.</li>
 * </ul>
 *
 * <p>A fixpoint over the call graph handles recursion. The conservative
 * fallback (no summary, or an unknown callee) makes every argument cyclic and
 * every return value reach every argument.
 */
public final class CyclicityEffects {

    private CyclicityEffects() {}

    /**
     * Sentinel "reach" tag for a value whose cyclicity is <em>globally unknown</em>
     * — it may reach a structure held in a static field. Unlike a parameter index
     * (always {@code ≥ 0}), a value carrying this tag must never be inferred acyclic
     * from the call site's parameter cyclicity: a {@code getstatic} can pull out an
     * arbitrarily cyclic structure stashed earlier by a {@code putstatic}, and that
     * cyclicity is invisible to the reaches-parameter abstraction (audit U3). The
     * tag propagates through return-reach exactly like a parameter index; consumers
     * that index {@code args} by a reach value must skip it ({@code j < 0}).
     */
    static final int STATIC_TAINT = Integer.MIN_VALUE;

    /**
     * Sentinel "reach" tag for a value that is <em>intrinsically cyclic</em>: a structure the
     * method made self-referential on a FRESH object (e.g. {@code n.next = n}) and then
     * returns. Such a value reaches no parameter and no static, so the reaches-parameter
     * abstraction would otherwise infer it acyclic (audit U3) — a caller walking it then looks
     * to decrease a finite path length and is falsely proved terminating. Like
     * {@link #STATIC_TAINT}, it propagates through return-reach and forces "cyclic" at the call
     * site; consumers indexing {@code args} by a reach value must skip it ({@code j < 0}).
     */
    static final int SELF_CYCLIC = Integer.MIN_VALUE + 1;

    /** Per-program summary: {@code mutated} and {@code returnReaches} keyed by method name. */
    public static final class Summary {
        public final Map<String, Set<Integer>> mutated;
        public final Map<String, Set<Integer>> returnReaches;
        /**
         * Resolution oracle for the call-aware accessors. The maps are keyed by BARE
         * method name and merge same-named loaded methods — a sound union for a call
         * that RESOLVES to (one of) them, but NOT an over-approximation of an
         * EXTERNAL callee that merely shares the name (audit S2): a loaded pure
         * {@code add} must not lend "mutates nothing" to {@code java.util.List.add}.
         * {@code null} means no oracle: every call is treated as unresolved (the
         * conservative side).
         */
        private Program program;
        /**
         * Whole-program flag: some method builds a <em>cyclic heap structure</em> — a
         * {@code putfield} stores into a fresh object's own field a value that reaches
         * that same object ({@code n.next = n} / a loop that closes its spine), the
         * {@link #SELF_CYCLIC} pattern. False means no method in the program ever
         * creates such a cycle, so <em>no cyclic structure can exist</em> and every
         * reference value — including a method's reference inputs — is acyclic. This
         * discharges the speculative acyclic-input assumption to an unconditional one,
         * making a list/tree traversal's spine decrease strict (Def 37) even for a
         * method rooted at its own entry (an externally-callable {@code find}/{@code size}).
         *
         * <p>Gated on allocation identity (the 54dd9b9 sharing gate), so a benign
         * prepend {@code x.next = head} (fresh nodes) does NOT trip it while a real
         * self-cycle does — the precision that keeps {@code LinkedList} acyclic but
         * {@code CyclicalListDuplicate} cyclic. Sound but not complete: a cycle closed
         * across two <em>distinct</em> fresh allocations is not identity-detected here
         * (the reaches-parameter abstraction cannot separate it from a prepend); such a
         * new YES is cross-checked against iRankFinder.
         */
        public final boolean buildsCyclicHeap;

        Summary(Map<String, Set<Integer>> mutated, Map<String, Set<Integer>> returnReaches,
                boolean buildsCyclicHeap) {
            this.mutated = mutated;
            this.returnReaches = returnReaches;
            this.buildsCyclicHeap = buildsCyclicHeap;
        }

        Set<Integer> mutatedOf(String name) { return mutated.get(name); }
        Set<Integer> returnReachesOf(String name) { return returnReaches.get(name); }

        /**
         * Heap-mutation set for THIS call (actual indices, receiver = 0): the loaded
         * fixpoint set only when the call actually resolves to a loaded method;
         * otherwise the {@link JdkCallEffects} whitelist (a pure observer such as
         * {@code String.compareTo} mutates nothing — the single source of truth the
         * NC call rule must share, audit A1); {@code null} = unknown callee, the
         * caller treats every actual as possibly mutated.
         */
        public Set<Integer> mutatedAt(CallInstruction call) {
            if (resolvesLoaded(call)) return mutated.get(call.getMethodName());
            return JdkCallEffects.modifiedParams(call);
        }

        /**
         * Return-reach set for THIS call, resolution-guarded like {@link #mutatedAt}.
         * An external callee has no return-reach model: {@code null}, so its return
         * value stays conservatively cyclic.
         */
        public Set<Integer> returnReachesAt(CallInstruction call) {
            if (resolvesLoaded(call)) return returnReaches.get(call.getMethodName());
            return null;
        }

        private boolean resolvesLoaded(CallInstruction call) {
            // Closed dispatch, not exact resolution: a multi-target virtual call
            // on a loaded non-interface type (the visitor dispatch) is ambiguous
            // for resolve() yet every override is loaded, so the merged bare-name
            // set covers it. Exact-resolution-only would send it to the "unknown
            // callee" worst case and havoc every argument-sharing variable.
            return program != null && call != null
                    && program.dispatchClosedOverLoaded(call.getImplementationClasses(),
                            call.getMethodName(), call.getSignature());
        }
    }

    public static Summary compute(Program program, Map<String, Integer> initLocals) {
        // Keyed by bare method name to match the call-site lookups
        // (summary.mutatedOf(call.getMethodName())). Same-named methods in
        // different classes share an entry: their effects are merged (addAll),
        // a sound over-approximation. initLocals is likewise keyed by bare name.
        Map<String, Set<Integer>> mutated = new LinkedHashMap<String, Set<Integer>>();
        Map<String, Set<Integer>> returnReaches = new LinkedHashMap<String, Set<Integer>>();
        for (Method m : program.getMethods().values()) {
            mutated.putIfAbsent(m.getName(), new LinkedHashSet<Integer>());
            returnReaches.putIfAbsent(m.getName(), new LinkedHashSet<Integer>());
        }
        // buildsCyclicHeap is a monotone OR over every method, every fixpoint pass.
        boolean[] buildsCyclicHeap = new boolean[]{false};
        Summary summary = new Summary(mutated, returnReaches, false);
        summary.program = program;   // resolution oracle for the call-aware accessors

        // Per-method invariants — the control-flow frames, the allocation-identity
        // tokens and the intraprocedural sharing result — are pure functions of the
        // method body, independent of the summary the fixpoint refines. Computing
        // them once here (rather than inside analyseMethod on every pass) removes the
        // dominant cost: the sharing analysis is itself an intra-method fixpoint, so
        // recomputing it up to 64× per method was the whole-jar export hot spot.
        // Diagnostic hook: -Dbcterm.timeCyclicity reports the precompute vs fixpoint
        // split and the pass count (the factor by which hoisting the per-method
        // invariants out of the fixpoint divides the sharing-analysis work). Inert
        // when unset; mirrors the bcterm.forkJfr / memoBypass measurement hooks.
        boolean timeIt = Boolean.getBoolean("bcterm.timeCyclicity");
        long t0 = timeIt ? System.nanoTime() : 0L;
        Map<Method, Precomp> precomp = new IdentityHashMap<Method, Precomp>();
        for (Method m : program.getMethods().values()) {
            Integer n = initLocals.get(m.getName());
            if (n == null) continue;
            Precomp p = precompute(m, n.intValue());
            if (p != null) precomp.put(m, p);
        }
        long tPre = timeIt ? System.nanoTime() : 0L;

        boolean changed = true;
        int guard = 0;
        while (changed && guard++ < 64) {
            changed = false;
            for (Method m : program.getMethods().values()) {
                Integer n = initLocals.get(m.getName());
                if (n == null) continue;
                Precomp p = precomp.get(m);
                if (p == null) continue;   // no entry block — nothing to analyse
                boolean nonVoid = !"void".equals(m.getOutputType());
                Set<Integer> mutBefore = mutated.get(m.getName());
                Set<Integer> retBefore = returnReaches.get(m.getName());
                Set<Integer> mutAfter = new LinkedHashSet<Integer>();
                Set<Integer> retAfter = new LinkedHashSet<Integer>();
                analyseMethod(m, n.intValue(), nonVoid, summary, mutAfter, retAfter,
                        buildsCyclicHeap, p);
                if (mutBefore.addAll(mutAfter)) changed = true;
                if (retBefore.addAll(retAfter)) changed = true;
            }
        }
        if (changed) {
            // The call-graph fixpoint was cut off still ascending: mutated/returnReaches are
            // under-approximations of the fixpoint (a missed mutation can hide a heap cycle
            // and yield a false TERMINATES). Degrade to the sound worst case: an absent
            // entry is exactly what every consumer treats as "no summary" (all parameters
            // mutated, return conservatively cyclic — modifiedParams, the call transfer),
            // and buildsCyclicHeap = true withdraws the whole-program acyclicity discharge.
            mutated.clear();
            returnReaches.clear();
            buildsCyclicHeap[0] = true;
        }
        if (timeIt) {
            long end = System.nanoTime();
            System.err.printf("[timeCyclicity] methods=%d passes=%d precompute=%.0fms "
                    + "fixpoint=%.0fms total=%.0fms%n",
                    precomp.size(), guard, (tPre - t0) / 1e6, (end - tPre) / 1e6,
                    (end - t0) / 1e6);
        }
        // Re-wrap with the resolved whole-program cyclicity flag (the maps are shared).
        Summary out = new Summary(mutated, returnReaches, buildsCyclicHeap[0]);
        out.program = program;
        return out;
    }

    /**
     * Per-method invariants shared across every fixpoint pass: the control-flow
     * frames, the allocation-identity tokens and the intraprocedural sharing result.
     * None depend on the summary the fixpoint refines, so each is computed once (see
     * {@link #precompute}) instead of on every pass.
     */
    private static final class Precomp {
        final Map<BasicBlock, int[]> frameAt;
        final Map<BytecodeInstruction, Integer> allocIds;
        final Set<Integer> allAllocIds;
        final BytecodeSharingAnalysis.Result sharing;

        Precomp(Map<BasicBlock, int[]> frameAt, Map<BytecodeInstruction, Integer> allocIds,
                Set<Integer> allAllocIds, BytecodeSharingAnalysis.Result sharing) {
            this.frameAt = frameAt;
            this.allocIds = allocIds;
            this.allAllocIds = allAllocIds;
            this.sharing = sharing;
        }
    }

    /** Builds a method's pass-invariant {@link Precomp}, or {@code null} if it has no entry. */
    private static Precomp precompute(Method m, int n) {
        CFG cfg = m.getCfg();
        BasicBlock entry = m.getStartBlock();
        if (entry == null) return null;
        Map<BasicBlock, int[]> frameAt = frames(cfg, entry, n);
        Map<BytecodeInstruction, Integer> allocIds = allocIds(cfg);
        Set<Integer> allAllocIds = new HashSet<Integer>(allocIds.values());
        // Sharing gate for the self-cycle test (precision).
        // A `new` in a loop is ONE allocation site, so a prepend `x.next = head` (distinct
        // fresh nodes) intersects allocation identities exactly like a true self-cycle
        // `n.next = n` — over-tagging the returned acyclic list SELF_CYCLIC. A real cycle
        // needs `value` to reach `recv`, which implies they may-share; so the putfield only
        // marks an allocation cyclic when recv and value are NOT proven disjoint. Sound:
        // sharing is a may-analysis (untracked ⇒ treated as sharing); if it is unavailable
        // the gate is open (flag as before). Mirrors the intraprocedural getfield handling.
        BytecodeSharingAnalysis.Result sharing;
        try {
            sharing = BytecodeSharingAnalysis.analyze(m, n);
        } catch (RuntimeException unavailable) {
            sharing = null;
        }
        return new Precomp(frameAt, allocIds, allAllocIds, sharing);
    }

    /** One intraprocedural pass; accumulates {@code mutatedOut} and {@code returnOut}. */
    private static void analyseMethod(Method m, int n, boolean nonVoid, Summary summary,
            Set<Integer> mutatedOut, Set<Integer> returnOut, boolean[] buildsCyclicHeap,
            Precomp pre) {
        BasicBlock entry = m.getStartBlock();
        if (entry == null) return;
        CFG cfg = m.getCfg();

        Map<BasicBlock, int[]> frameAt = pre.frameAt;
        Map<BasicBlock, List<Set<Integer>>> entryState =
                new LinkedHashMap<BasicBlock, List<Set<Integer>>>();
        entryState.put(entry, initialState(n, frameAt.get(entry)));

        // Allocation identity: each `new` site gets a unique negative token so a putfield can
        // recognise a value stored back into its OWN fresh object (a self-cycle). cyclicAllocs
        // collects the sites found cyclic; rawReturn holds the returned value's raw tokens,
        // finalised below (allocation tokens stripped, a cyclic one surfaced as SELF_CYCLIC).
        Map<BytecodeInstruction, Integer> allocIds = pre.allocIds;
        Set<Integer> allAllocIds = pre.allAllocIds;
        Set<Integer> cyclicAllocs = new LinkedHashSet<Integer>();
        Set<Integer> rawReturn = new LinkedHashSet<Integer>();

        BytecodeSharingAnalysis.Result sharing = pre.sharing;

        Deque<BasicBlock> work = new ArrayDeque<BasicBlock>();
        work.add(entry);
        Set<BasicBlock> queued = new HashSet<BasicBlock>();
        queued.add(entry);
        int guard = 0;
        while (!work.isEmpty() && guard++ < 4096) {
            BasicBlock b = work.poll();
            queued.remove(b);
            List<Set<Integer>> in = entryState.get(b);
            if (in == null) continue;
            int[] bf = frameAt.get(b);
            int bLocals = bf == null ? in.size() : bf[0];
            List<Set<Integer>> out = transfer(b, copy(in), bLocals, summary, mutatedOut,
                    allocIds, allAllocIds, cyclicAllocs, sharing);

            Set<BasicBlock> succs = cfg.successorsOf(b);
            if (succs.isEmpty()) {
                if (nonVoid && out.size() > bLocals) rawReturn.addAll(out.get(out.size() - 1));
                continue;
            }
            for (BasicBlock s : succs) {
                List<Set<Integer>> sIn = stateFor(frameAt.get(s), out);
                if (join(entryState, s, sIn) && queued.add(s)) work.add(s);
            }
        }

        // Whole-program cyclicity: this method closed a self-cycle on one of its own
        // fresh allocations (identity- and sharing-gated, so a benign prepend does not
        // count). One such site anywhere means a cyclic structure can exist in the heap.
        if (!cyclicAllocs.isEmpty()) buildsCyclicHeap[0] = true;

        // Finalise return-reach: keep parameter indices and STATIC_TAINT; drop the internal
        // allocation tokens, but if the returned value reaches a fresh object found cyclic,
        // surface that as SELF_CYCLIC (audit U3). An already-tagged SELF_CYCLIC (from a callee
        // that returns a cyclic fresh structure) carries through.
        for (int t : rawReturn) {
            if (t == STATIC_TAINT || t == SELF_CYCLIC) returnOut.add(t);
            else if (allAllocIds.contains(t)) {
                if (cyclicAllocs.contains(t)) returnOut.add(SELF_CYCLIC);
            } else {
                returnOut.add(t);   // a parameter index (≥ 0)
            }
        }
    }

    /**
     * Unique negative identity token per {@code new} site — distinct from parameter indices
     * ({@code ≥ 0}) and the {@link #STATIC_TAINT}/{@link #SELF_CYCLIC} sentinels — so a
     * putfield can tell a value stored into its own fresh object from one stored elsewhere.
     */
    private static Map<BytecodeInstruction, Integer> allocIds(CFG cfg) {
        Map<BytecodeInstruction, Integer> ids = new IdentityHashMap<BytecodeInstruction, Integer>();
        int next = -1000;
        for (BasicBlock b : cfg.getBlocks())
            for (BytecodeInstruction i : b.getInstructions())
                if (i instanceof NewInstruction) ids.put(i, Integer.valueOf(next--));
        return ids;
    }

    /**
     * Add only caller-visible reach tokens — parameter indices and {@link #STATIC_TAINT} — to
     * {@code dst}, skipping the internal allocation identities and the {@link #SELF_CYCLIC}
     * tag (meaningless to a caller's mutated-parameter view).
     */
    private static void addReachable(Set<Integer> dst, Set<Integer> src) {
        for (int t : src) if (t == STATIC_TAINT || t >= 0) dst.add(t);
    }

    /** Simulates one block; returns the exit slot-state. Accumulates mutated params. */
    private static List<Set<Integer>> transfer(BasicBlock b, List<Set<Integer>> state,
            int nLocals, Summary summary, Set<Integer> mutatedOut,
            Map<BytecodeInstruction, Integer> allocIds, Set<Integer> allAllocIds,
            Set<Integer> cyclicAllocs, BytecodeSharingAnalysis.Result sharing) {
        Deque<Set<Integer>> stack = new ArrayDeque<Set<Integer>>();
        int split = Math.min(nLocals, state.size());
        List<Set<Integer>> locals = new ArrayList<Set<Integer>>(state.subList(0, split));
        for (int i = split; i < state.size(); i++) stack.addLast(state.get(i));

        List<BytecodeInstruction> instrs = b.getInstructions();
        for (int ii = 0; ii < instrs.size(); ii++) {
            BytecodeInstruction instr = instrs.get(ii);
            if (instr instanceof LoadInstruction) {
                int idx = ((LoadInstruction) instr).getIndex();
                stack.addLast(idx < locals.size() ? new LinkedHashSet<Integer>(locals.get(idx))
                        : new LinkedHashSet<Integer>());
            } else if (instr instanceof StoreInstruction) {
                int idx = ((StoreInstruction) instr).getIndex();
                Set<Integer> v = pop(stack);
                while (locals.size() <= idx) locals.add(new LinkedHashSet<Integer>());
                locals.set(idx, v);
            } else if (instr instanceof NewInstruction) {
                Set<Integer> fresh = new LinkedHashSet<Integer>();
                Integer id = allocIds.get(instr);
                if (id != null) fresh.add(id);   // tag this allocation's identity
                stack.addLast(fresh);
            } else if (instr instanceof ConstInstruction) {
                stack.addLast(new LinkedHashSet<Integer>());
            } else if (instr instanceof CatchInstruction) {
                // Handler entry: discard the stack, push the exception slot (reaches
                // no caller parameter on its own — fresh capture).
                stack.clear();
                stack.addLast(new LinkedHashSet<Integer>());
            } else if (instr instanceof DupInstruction) {
                Set<Integer> top = stack.isEmpty() ? new LinkedHashSet<Integer>() : stack.peekLast();
                stack.addLast(new LinkedHashSet<Integer>(top));
            } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
                pop(stack);
                stack.addLast(new LinkedHashSet<Integer>());   // negation/conversion: scalar, reaches no params
            } else if (instr instanceof StackShuffleInstruction) {
                // deep-copy reach-sets so a duplicate does not alias its source's set.
                StackShuffleInstruction.apply(((StackShuffleInstruction) instr).getKind(),
                        stack, LinkedHashSet::new, LinkedHashSet::new);
            } else if (instr instanceof PopInstruction) {
                int cnt = ((PopInstruction) instr).getCount();
                for (int c = 0; c < cnt && !stack.isEmpty(); c++) stack.pollLast();
            } else if (instr instanceof GetFieldInstruction) {
                stack.addLast(new LinkedHashSet<Integer>(pop(stack))); // field reaches receiver's params
            } else if (instr instanceof PutFieldInstruction) {
                Set<Integer> value = pop(stack);
                Set<Integer> recv = pop(stack);
                // Self-cycle: a value stored into recv that reaches recv's OWN fresh object
                // makes that object cyclic (e.g. n.next = n) — audit U3. But a `new` in a loop
                // is one allocation site, so a prepend `x.next = head` (distinct fresh nodes)
                // intersects identities just like a real self-cycle. A cycle needs `value` to
                // reach `recv`, which implies they may-share; skip the tag when sharing PROVES
                // them disjoint (sharing is a sound may-analysis; unavailable ⇒ keep tagging).
                boolean mayShare = sharing == null || sharing.valueMayShareReceiver(b, ii);
                if (mayShare)
                    for (int a : recv)
                        if (allAllocIds.contains(a) && value.contains(a)) cyclicAllocs.add(a);
                addReachable(mutatedOut, recv);    // writing into receiver mutates its params
            } else if (instr instanceof AddInstruction || instr instanceof SubInstruction
                    || instr instanceof MulInstruction || instr instanceof DivInstruction
                    || instr instanceof ShlInstruction || instr instanceof ShrInstruction
                    || instr instanceof OpaqueIntOpInstruction) {
                pop(stack); pop(stack);
                stack.addLast(new LinkedHashSet<Integer>());
            } else if (instr instanceof IncInstruction) {
                // int local, no reference effect
            } else if (instr instanceof IfEqOfTypeInstruction
                    || instr instanceof IfNeOfTypeInstruction) {
                pop(stack);
            } else if (instr instanceof IfCmpInstruction) {
                pop(stack); pop(stack);
            } else if (instr instanceof ArrayLengthInstruction) {
                pop(stack);
                stack.addLast(new LinkedHashSet<Integer>());   // length: int, reaches no params
            } else if (instr instanceof NewArrayInstruction) {
                for (int d = 0; d < ((NewArrayInstruction) instr).getDimensions(); d++) pop(stack);
                stack.addLast(new LinkedHashSet<Integer>());   // fresh array reaches no caller params
            } else if (instr instanceof ArrayLoadInstruction) {
                pop(stack);                                     // index
                Set<Integer> array = pop(stack);
                stack.addLast(((ArrayLoadInstruction) instr).isReferenceElement()
                        ? new LinkedHashSet<Integer>(array)     // element reaches the array's params
                        : new LinkedHashSet<Integer>());        // primitive: reaches none
            } else if (instr instanceof ArrayStoreInstruction) {
                Set<Integer> value = pop(stack);                // value
                pop(stack);                                     // index
                Set<Integer> array = pop(stack);                // array
                if (((ArrayStoreInstruction) instr).isReferenceElement()) {
                    addReachable(mutatedOut, array);            // writing mutates the array's params
                    addReachable(mutatedOut, value);
                }
            } else if (instr instanceof GetStaticInstruction) {
                // A primitive static is an acyclic int; a REFERENCE static may hold an
                // arbitrarily cyclic structure (put there by some putstatic), so tag it
                // STATIC_TAINT — it must not be inferred acyclic downstream (audit U3).
                Set<Integer> v = new LinkedHashSet<Integer>();
                if (!((GetStaticInstruction) instr).isPrimitive()) v.add(STATIC_TAINT);
                stack.addLast(v);
            } else if (instr instanceof PutStaticInstruction) {
                pop(stack);
            } else if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                List<Set<Integer>> args = new ArrayList<Set<Integer>>();
                for (int i = 0; i < call.getActualCount(); i++) args.add(0, pop(stack));
                // Call-aware lookup: a loaded homonym's effects only apply when the
                // call RESOLVES to a loaded method (audit S2); an external callee
                // gets the JDK whitelist or the conservative fallback.
                Set<Integer> calleeMut = summary.mutatedAt(call);
                if (calleeMut != null) {
                    for (int j : calleeMut) if (j >= 0 && j < args.size()) addReachable(mutatedOut, args.get(j));
                } else {
                    for (Set<Integer> a : args) addReachable(mutatedOut, a);  // unknown callee
                }
                if (!"void".equals(call.getReturnType())) {
                    Set<Integer> res = new LinkedHashSet<Integer>();
                    Set<Integer> calleeRet = summary.returnReachesAt(call);
                    if (calleeRet != null) {
                        // Propagate the callee's return-reach: a parameter index resolves
                        // to that actual's reach-set; the STATIC_TAINT tag (j < 0) carries
                        // through unchanged (the callee returns a static-derived value).
                        for (int j : calleeRet) {
                            if (j == STATIC_TAINT) res.add(STATIC_TAINT);
                            else if (j == SELF_CYCLIC) res.add(SELF_CYCLIC);
                            else if (j >= 0 && j < args.size()) res.addAll(args.get(j));
                        }
                    } else {
                        for (Set<Integer> a : args) res.addAll(a);     // unknown callee
                    }
                    stack.addLast(res);
                }
            }
        }
        List<Set<Integer>> exit = new ArrayList<Set<Integer>>(locals);
        for (Set<Integer> s : stack) exit.add(s);
        return exit;
    }

    // =========================================================================
    // Frame / state plumbing
    // =========================================================================

    private static List<Set<Integer>> initialState(int n, int[] frame) {
        List<Set<Integer>> st = new ArrayList<Set<Integer>>();
        int locals = frame == null ? n : frame[0];
        for (int i = 0; i < locals; i++) {
            Set<Integer> s = new LinkedHashSet<Integer>();
            if (i < n) s.add(Integer.valueOf(i));   // entry param i reaches itself
            st.add(s);
        }
        return st;
    }

    private static List<Set<Integer>> stateFor(int[] frame, List<Set<Integer>> exit) {
        int slots = frame == null ? exit.size() : frame[0] + frame[1];
        List<Set<Integer>> st = new ArrayList<Set<Integer>>();
        for (int i = 0; i < slots; i++) {
            st.add(i < exit.size() ? new LinkedHashSet<Integer>(exit.get(i)) : new LinkedHashSet<Integer>());
        }
        return st;
    }

    private static boolean join(Map<BasicBlock, List<Set<Integer>>> entryState,
            BasicBlock s, List<Set<Integer>> in) {
        List<Set<Integer>> cur = entryState.get(s);
        if (cur == null) { entryState.put(s, in); return true; }
        boolean changed = false;
        for (int i = 0; i < Math.min(cur.size(), in.size()); i++) {
            if (cur.get(i).addAll(in.get(i))) changed = true;
        }
        return changed;
    }

    private static List<Set<Integer>> copy(List<Set<Integer>> in) {
        List<Set<Integer>> out = new ArrayList<Set<Integer>>();
        for (Set<Integer> s : in) out.add(new LinkedHashSet<Integer>(s));
        return out;
    }

    private static Set<Integer> pop(Deque<Set<Integer>> stack) {
        return stack.isEmpty() ? new LinkedHashSet<Integer>() : stack.pollLast();
    }

    private static Map<BasicBlock, int[]> frames(CFG cfg, BasicBlock entry, int n) {
        Map<BasicBlock, int[]> frameAt = new LinkedHashMap<BasicBlock, int[]>();
        frameAt.put(entry, new int[]{n, 0});
        Deque<BasicBlock> q = new ArrayDeque<BasicBlock>();
        Set<BasicBlock> seen = new HashSet<BasicBlock>();
        q.add(entry); seen.add(entry);
        while (!q.isEmpty()) {
            BasicBlock b = q.poll();
            int[] f = frameAt.get(b);
            int[] exit = simulate(b.getInstructions(), f[0], f[1]);
            for (BasicBlock s : cfg.successorsOf(b)) {
                if (!frameAt.containsKey(s)) frameAt.put(s, exit);
                if (seen.add(s)) q.add(s);
            }
        }
        return frameAt;
    }

    private static int[] simulate(List<BytecodeInstruction> instrs, int nLocals, int mStack) {
        for (BytecodeInstruction in : instrs) {
            if (in instanceof CatchInstruction) mStack = 1;
            else if (in instanceof LoadInstruction || in instanceof NewInstruction
                    || in instanceof ConstInstruction || in instanceof DupInstruction) mStack++;
            else if (in instanceof StackShuffleInstruction)
                mStack += ((StackShuffleInstruction) in).stackDelta();
            else if (in instanceof NegInstruction || in instanceof OpaqueUnaryInstruction) { /* net 0 */ }
            else if (in instanceof PopInstruction)
                mStack = Math.max(0, mStack - ((PopInstruction) in).getCount());
            else if (in instanceof StoreInstruction) {
                nLocals = Math.max(nLocals, ((StoreInstruction) in).getIndex() + 1);
                mStack = Math.max(0, mStack - 1);
            } else if (in instanceof AddInstruction || in instanceof SubInstruction
                    || in instanceof MulInstruction || in instanceof DivInstruction
                    || in instanceof ShlInstruction || in instanceof ShrInstruction
                    || in instanceof OpaqueIntOpInstruction
                    || in instanceof IfEqOfTypeInstruction || in instanceof IfNeOfTypeInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (in instanceof IfCmpInstruction || in instanceof PutFieldInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (in instanceof IncInstruction) {
                nLocals = Math.max(nLocals, ((IncInstruction) in).getIndex() + 1);
            } else if (in instanceof ArrayLengthInstruction) {
                /* net 0 */
            } else if (in instanceof NewArrayInstruction) {
                mStack = Math.max(0, mStack - ((NewArrayInstruction) in).getDimensions() + 1);
            } else if (in instanceof ArrayLoadInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (in instanceof ArrayStoreInstruction) {
                mStack = Math.max(0, mStack - 3);
            } else if (in instanceof GetStaticInstruction) {
                mStack++;
            } else if (in instanceof PutStaticInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (in instanceof CallInstruction) {
                CallInstruction c = (CallInstruction) in;
                mStack = Math.max(0, mStack - c.getActualCount());
                if (!"void".equals(c.getReturnType())) mStack++;
            }
        }
        return new int[]{nLocals, mStack};
    }
}
