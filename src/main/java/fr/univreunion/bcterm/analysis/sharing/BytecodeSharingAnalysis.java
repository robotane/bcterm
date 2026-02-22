package fr.univreunion.bcterm.analysis.sharing;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.bytecode.AddInstruction;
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
import fr.univreunion.bcterm.bytecode.ArrayLengthInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLoadInstruction;
import fr.univreunion.bcterm.bytecode.ArrayStoreInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.NewArrayInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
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
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.analysis.Fixpoints;
import fr.univreunion.bcterm.program.Method;

/**
 * Intraprocedural bytecode pair-sharing analysis.
 *
 * <p>The analysis computes the {@link Sh} state before and after each bytecode
 * instruction over paper-style abstract names: {@code l<i>} for locals,
 * {@code s<i>} for stack entries, and {@code t<i>} for temporaries introduced
 * during abstract execution. CFG joins are set union in {@link Sh}.
 */
public final class BytecodeSharingAnalysis {

    private BytecodeSharingAnalysis() {}

    public static Result analyze(Method method, int initLocals) {
        return analyze(method, initLocals, Collections.<Long>emptySet());
    }

    /**
     * Sharing analysis with a caller-supplied <em>may-share</em> seed.
     *
     * @param maySharePairs unordered pairs {@code i*1000 + j} (i &lt; j) of input
     *        local slots that <em>may</em> share at method entry. Reference
     *        parameters not connected by such a pair are taken to be disjoint at
     *        entry (the precise, call-context-specialised case); passing every
     *        reference pair models the sound worst case for an unknown caller.
     */
    public static Result analyze(Method method, int initLocals, Set<Long> maySharePairs) {
        return analyze(method, initLocals, maySharePairs,
                Fixpoints.cap(method.getCfg().getBlocks().size()));
    }

    /**
     * Package-private overload with an explicit iteration cap, for exercising the
     * non-convergence guard ({@link Fixpoints#diverged}) with an injected small cap.
     */
    static Result analyze(Method method, int initLocals, Set<Long> maySharePairs, int cap) {
        CFG cfg = method.getCfg();
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks.isEmpty()) return Result.empty();

        Map<BasicBlock, int[]> frameAt = computeFrames(cfg, blocks.get(0), initLocals);
        Map<BasicBlock, Sh> entry = new LinkedHashMap<BasicBlock, Sh>();
        BasicBlock start = blocks.get(0);
        entry.put(start, initialSharing(method, initLocals, maySharePairs));

        boolean changed;
        int guard = 0;
        do {
            changed = false;
            guard++;
            for (BasicBlock block : blocks) {
                Sh in = entry.get(block);
                int[] frame = frameAt.get(block);
                if (in == null || frame == null) continue;

                Transfer out = transfer(block.getInstructions(), frame[0], frame[1],
                        in, null, null, null, null);
                for (BasicBlock succ : cfg.successorsOf(block)) {
                    int[] succFrame = frameAt.get(succ);
                    if (succFrame == null) continue;
                    Sh candidate = remap(out, succFrame[0], succFrame[1]);
                    Sh previous = entry.get(succ);
                    Sh joined = previous == null ? candidate : previous.union(candidate);
                    if (!joined.equals(previous)) {
                        entry.put(succ, joined);
                        changed = true;
                    }
                }
            }
        } while (changed && guard < cap);
        if (changed) throw Fixpoints.diverged(method, "sharing", cap);

        Map<BasicBlock, List<Sh>> before = new LinkedHashMap<BasicBlock, List<Sh>>();
        Map<BasicBlock, List<Sh>> after = new LinkedHashMap<BasicBlock, List<Sh>>();
        Map<BasicBlock, List<Set<String>>> fieldWriteAffected =
                new LinkedHashMap<BasicBlock, List<Set<String>>>();
        Map<BasicBlock, List<Boolean>> valueSharesRecv =
                new LinkedHashMap<BasicBlock, List<Boolean>>();
        for (BasicBlock block : blocks) {
            Sh in = entry.get(block);
            int[] frame = frameAt.get(block);
            if (in == null || frame == null) continue;
            List<Sh> states = new ArrayList<Sh>();
            List<Sh> afterStates = new ArrayList<Sh>();
            List<Set<String>> affected = new ArrayList<Set<String>>();
            List<Boolean> vsr = new ArrayList<Boolean>();
            transfer(block.getInstructions(), frame[0], frame[1],
                    in, states, afterStates, affected, vsr);
            before.put(block, Collections.unmodifiableList(states));
            after.put(block, Collections.unmodifiableList(afterStates));
            fieldWriteAffected.put(block, Collections.unmodifiableList(affected));
            valueSharesRecv.put(block, Collections.unmodifiableList(vsr));
        }

        return new Result(entry, before, after, fieldWriteAffected, valueSharesRecv);
    }

    private static Map<BasicBlock, int[]> computeFrames(CFG cfg, BasicBlock entry, int initLocals) {
        Map<BasicBlock, int[]> frameAt = new LinkedHashMap<BasicBlock, int[]>();
        frameAt.put(entry, new int[]{initLocals, 0});

        Deque<BasicBlock> queue = new ArrayDeque<BasicBlock>();
        queue.add(entry);

        while (!queue.isEmpty()) {
            BasicBlock block = queue.poll();
            int[] frame = frameAt.get(block);
            int[] exit = simulateCounts(block.getInstructions(), frame[0], frame[1]);
            for (BasicBlock succ : cfg.successorsOf(block)) {
                if (!frameAt.containsKey(succ)) {
                    frameAt.put(succ, new int[]{exit[0], exit[1]});
                    queue.add(succ);
                }
            }
        }
        return frameAt;
    }

    private static Sh initialSharing(Method method, int initLocals, Set<Long> maySharePairs) {
        Set<SharingPair> out = new LinkedHashSet<SharingPair>();
        List<String> types = initialLocalTypes(method, initLocals);
        for (int i = 0; i < initLocals; i++) {
            String type = i < types.size() ? types.get(i) : null;
            if (isReferenceLike(type)) out.add(new SharingPair("l" + i, "l" + i));
        }
        // Cross-parameter sharing for every reference pair the caller could not
        // prove disjoint. Without this seed, distinct reference parameters are
        // assumed independent, which is unsound when a caller passes aliasing
        // arguments (e.g. sh1.expand(sh1.next)).
        for (Long key : maySharePairs) {
            long k = key.longValue();
            int i = (int) (k / 1000L), j = (int) (k % 1000L);
            if (i < 0 || j < 0 || i >= initLocals || j >= initLocals) continue;
            String ti = i < types.size() ? types.get(i) : null;
            String tj = j < types.size() ? types.get(j) : null;
            if (isReferenceLike(ti) && isReferenceLike(tj)) {
                out.add(new SharingPair("l" + i, "l" + j));
            }
        }
        return out.isEmpty() ? Sh.empty() : Sh.ofOwned(out);
    }

    private static List<String> initialLocalTypes(Method method, int initLocals) {
        List<String> types = new ArrayList<String>();
        // Static detection via access flags (Method.isStatic), not a name
        // heuristic: a non-"main" static method must not get a phantom receiver
        // slot. Mirrors the ClpPlExporter.computeInitLocals fix.
        boolean isStatic = method.isStatic();
        if (!isStatic) types.add(null);

        String sig = method.getSignature();
        int open = sig == null ? -1 : sig.indexOf('(');
        int close = sig == null ? -1 : sig.indexOf(')');
        if (open >= 0 && close > open + 1) {
            String params = sig.substring(open + 1, close).trim();
            if (!params.isEmpty()) {
                for (String p : params.split(",")) types.add(p.trim());
            }
        }
        while (types.size() < initLocals) types.add(null);
        return types;
    }

    private static boolean isReferenceLike(String type) {
        return type == null || !isPrimitive(type);
    }

    private static boolean isPrimitive(String type) {
        return "int".equals(type) || "long".equals(type) || "float".equals(type)
                || "double".equals(type) || "boolean".equals(type)
                || "char".equals(type) || "byte".equals(type) || "short".equals(type);
    }

    private static Transfer transfer(List<BytecodeInstruction> instrs, int nLocals, int mStack,
                                     Sh in, List<Sh> before, List<Sh> after,
                                     List<Set<String>> fieldWriteAffected,
                                     List<Boolean> valueSharesRecv) {
        Frame frame = new Frame(nLocals, mStack);
        Sh sh = in;

        for (BytecodeInstruction instr : instrs) {
            if (before != null) before.add(sh);
            if (fieldWriteAffected != null) {
                fieldWriteAffected.add(putFieldAffected(instr, frame, sh));
            }
            if (valueSharesRecv != null) {
                valueSharesRecv.add(putFieldValueSharesReceiver(instr, frame, sh));
            }
            sh = apply(instr, frame, sh);
            if (after != null) after.add(sh);
        }
        return new Transfer(frame, sh);
    }

    /**
     * For a {@code putfield}, whether the stored value may-share the receiver under
     * {@code sh} (the state BEFORE the write) — {@code true} (conservative) for any
     * other instruction or when an operand is missing. A real self-cycle
     * {@code recv.f = value} needs value to reach recv, which implies they may-share;
     * the cyclicity-effects self-cycle tag is gated on this so a fresh-node prepend
     * {@code x.next = head} (distinct nodes from one loop allocation site) is not
     * mistaken for a cycle.
     */
    private static Boolean putFieldValueSharesReceiver(BytecodeInstruction instr, Frame frame, Sh sh) {
        if (!(instr instanceof PutFieldInstruction)) return Boolean.TRUE;
        String[] stack = frame.stack.toArray(new String[0]);
        if (stack.length < 2) return Boolean.TRUE;
        String value = stack[stack.length - 1];
        String receiver = stack[stack.length - 2];
        // shares() is reflexive (varsSharingWith always includes the query name), so a true
        // self-cycle recv.f = recv (same operand) and any sharing pair stay TRUE. An untracked
        // operand is a freshly-allocated, not-yet-linked node — genuinely disjoint — so it
        // correctly yields FALSE. The consumer (CyclicityEffects) acts on this only when recv
        // and value both reach a LOCAL `new` site, where operands are exactly such fresh nodes
        // (getfield results are tracked via fieldReadSharing), so the answer is reliable.
        return Boolean.valueOf(shares(sh, value, receiver));
    }

    private static Set<String> putFieldAffected(BytecodeInstruction instr, Frame frame, Sh sh) {
        if (!(instr instanceof PutFieldInstruction)) return Collections.emptySet();
        String[] stack = frame.stack.toArray(new String[0]);
        if (stack.length < 2) return Collections.emptySet();
        String receiver = stack[stack.length - 2];
        return varsSharingWith(sh, receiver);
    }

    private static Sh apply(BytecodeInstruction instr, Frame frame, Sh sh) {
        if (instr instanceof LoadInstruction) {
            int idx = ((LoadInstruction) instr).getIndex();
            String var = idx < frame.locals.size() ? frame.locals.get(idx) : "l" + idx;
            frame.stack.addLast(var);

        } else if (instr instanceof StoreInstruction) {
            int idx = ((StoreInstruction) instr).getIndex();
            String top = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            while (frame.locals.size() <= idx) frame.locals.add("l" + frame.locals.size());
            frame.locals.set(idx, top);

        } else if (instr instanceof NewInstruction) {
            String v = frame.fresh();
            sh = sh.with(v, v);
            frame.stack.addLast(v);

        } else if (instr instanceof ConstInstruction) {
            frame.stack.addLast(frame.fresh());

        } else if (instr instanceof DupInstruction) {
            String top = frame.stack.isEmpty() ? frame.fresh() : frame.stack.peekLast();
            frame.stack.addLast(top);

        } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
            // pop a number, push its negation (an int — shares with nothing).
            if (!frame.stack.isEmpty()) frame.stack.pollLast();
            frame.stack.addLast(frame.fresh());

        } else if (instr instanceof StackShuffleInstruction) {
            // swap / dup-with-burial: a pure element permutation. Duplicated value-ids
            // are reused, so a copy shares exactly what its original shares.
            StackShuffleInstruction.apply(((StackShuffleInstruction) instr).getKind(),
                    frame.stack, frame::fresh);

        } else if (instr instanceof CatchInstruction) {
            // Handler entry: discard the operand stack, push one fresh exception ref.
            frame.stack.clear();
            frame.stack.addLast(frame.fresh());

        } else if (instr instanceof PopInstruction) {
            int cnt = ((PopInstruction) instr).getCount();
            for (int c = 0; c < cnt && !frame.stack.isEmpty(); c++) {
                String popped = frame.stack.pollLast();
                // Discarding a value: if no live frame slot still names it, drop its
                // sharing pairs. Keeping a dead value's pairs lets a transitive query
                // route through it and spuriously link two disjoint live operands
                // (e.g. a discarded `a.f(b)` result that shares with both a and b).
                if (!frame.locals.contains(popped) && !frame.stack.contains(popped)) {
                    sh = pruneVar(sh, popped);
                }
            }

        } else if (instr instanceof GetFieldInstruction) {
            String receiver = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            String res = frame.fresh();
            sh = fieldReadSharing(sh, receiver, res);
            frame.stack.addLast(res);

        } else if (instr instanceof PutFieldInstruction) {
            String value = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            String receiver = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            sh = fieldWriteSharing(sh, receiver, value);

        } else if (instr instanceof AddInstruction || instr instanceof SubInstruction || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();
            if (!frame.stack.isEmpty()) frame.stack.pollLast();
            frame.stack.addLast(frame.fresh());

        } else if (instr instanceof IncInstruction) {
            int idx = ((IncInstruction) instr).getIndex();
            if (idx < frame.locals.size()) frame.locals.set(idx, frame.fresh());

        } else if (instr instanceof IfEqOfTypeInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();

        } else if (instr instanceof IfNeOfTypeInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();

        } else if (instr instanceof IfCmpInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();
            if (!frame.stack.isEmpty()) frame.stack.pollLast();

        } else if (instr instanceof ArrayLengthInstruction) {
            // pop array ref, push its length (an int — shares with nothing)
            if (!frame.stack.isEmpty()) frame.stack.pollLast();
            frame.stack.addLast(frame.fresh());

        } else if (instr instanceof NewArrayInstruction) {
            for (int d = 0; d < ((NewArrayInstruction) instr).getDimensions()
                    && !frame.stack.isEmpty(); d++) frame.stack.pollLast();
            String v = frame.fresh();
            sh = sh.with(v, v);                     // fresh array reference
            frame.stack.addLast(v);

        } else if (instr instanceof ArrayLoadInstruction) {
            String index = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            String array = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            if (((ArrayLoadInstruction) instr).isReferenceElement()) {
                // element reachable from the array — may share with it (like a field read)
                String res = frame.fresh();
                sh = fieldReadSharing(sh, array, res);
                frame.stack.addLast(res);
            } else {
                frame.stack.addLast(frame.fresh());      // primitive element: no sharing
            }

        } else if (instr instanceof ArrayStoreInstruction) {
            String value = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            if (!frame.stack.isEmpty()) frame.stack.pollLast();   // index
            String array = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            if (((ArrayStoreInstruction) instr).isReferenceElement()) {
                sh = fieldWriteSharing(sh, array, value); // value becomes reachable from array
            }

        } else if (instr instanceof GetStaticInstruction) {
            String v = frame.fresh();
            if (!((GetStaticInstruction) instr).isPrimitive()) sh = sh.with(v, v);
            frame.stack.addLast(v);

        } else if (instr instanceof PutStaticInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();

        } else if (instr instanceof CallInstruction) {
            sh = applyCall((CallInstruction) instr, frame, sh);
        }
        return sh;
    }

    private static Sh applyCall(CallInstruction call, Frame frame, Sh sh) {
        int argc = call.getActualCount();        // p (+1 receiver unless static)
        boolean hasReceiver = !call.isStatic();
        List<String> args = new ArrayList<String>();
        for (int i = 0; i < argc; i++) {
            if (!frame.stack.isEmpty()) args.add(0, frame.stack.pollLast());
        }

        // Which actuals are references (a primitive cannot share). args[0] is the
        // receiver for a virtual call (always a reference); the rest map to the
        // declared formal parameter types.
        List<String> ptypes = parameterTypes(call);
        boolean[] isRef = new boolean[args.size()];
        for (int i = 0; i < args.size(); i++) {
            int paramIdx = hasReceiver ? i - 1 : i;
            isRef[i] = (hasReceiver && i == 0)
                    || (paramIdx >= 0 && paramIdx < ptypes.size()
                        && isReferenceLike(ptypes.get(paramIdx)));
        }

        // Accumulate every induced pair into one set and wrap once, instead of a
        // chain of full-set-copying unions (per-unit churn, the export hot spot).
        Set<SharingPair> out = new LinkedHashSet<SharingPair>(sh.getPairs());

        if ("<init>".equals(call.getMethodName()) && !args.isEmpty()) {
            String receiver = args.get(0);
            for (int i = 1; i < args.size(); i++) {
                out.add(new SharingPair(receiver, args.get(i)));
            }
        }

        // Actual↔actual sharing (Secci-Spoto seCall, §5.3): an unsummarised callee
        // may link any two REFERENCE actuals through the heap (e.g.
        // `void link(Node x, Node y){ x.next = y; }`), so after the call every pair
        // of reference actuals may share. A reference-returning call already induces
        // this transitively (both actuals share with the fresh result), but a VOID
        // or primitive-returning callee adds no result, so the pairs would be missed
        // and the caller would wrongly treat the two arguments as disjoint — unsound
        // localUnchanged / suppressed field-write growth downstream (audit U6).
        for (int i = 0; i < args.size(); i++) {
            if (!isRef[i]) continue;
            for (int j = i + 1; j < args.size(); j++) {
                if (isRef[j]) out.add(new SharingPair(args.get(i), args.get(j)));
            }
        }

        String ret = call.getReturnType();
        if (!"void".equals(ret)) {
            String res = frame.fresh();
            if (isReferenceLike(ret)) {
                // Sound worst case for an unsummarised reference-returning callee
                // (Secci-Spoto seCall, §5.3): the result may share with any
                // reference actual — it can be the receiver's reachable
                // structure, an argument itself, or a fresh object that captures
                // an argument. Without this, res was a fresh DISJOINT name, so a
                // later use of res as a putfield receiver / call argument would
                // be wrongly proven non-sharing → unsound localUnchanged and
                // suppressed field-write growth. Linking res to the reference
                // actuals (and giving it a self-pair) keeps the downstream
                // path-length reasoning conservative.
                out.add(new SharingPair(res, res));
                for (int i = 0; i < args.size(); i++) {
                    if (isRef[i]) out.add(new SharingPair(res, args.get(i)));
                }
            }
            frame.stack.addLast(res);
        }
        return Sh.ofOwned(out);
    }

    /** Formal parameter types parsed from a call signature {@code (T1,...,Tn):R}. */
    private static List<String> parameterTypes(CallInstruction call) {
        List<String> types = new ArrayList<String>();
        String sig = call.getSignature();
        int open = sig == null ? -1 : sig.indexOf('(');
        int close = sig == null ? -1 : sig.indexOf(')');
        if (open >= 0 && close > open + 1) {
            String params = sig.substring(open + 1, close).trim();
            if (!params.isEmpty()) {
                for (String p : params.split(",")) types.add(p.trim());
            }
        }
        return types;
    }

    private static Sh fieldReadSharing(Sh sh, String receiver, String res) {
        Set<SharingPair> out = new LinkedHashSet<SharingPair>(sh.getPairs());
        out.add(new SharingPair(receiver, res));
        out.add(new SharingPair(res, res));
        for (SharingPair p : sh.getPairs()) {
            if (p.a.equals(receiver)) out.add(new SharingPair(res, p.b));
            if (p.b.equals(receiver)) out.add(new SharingPair(res, p.a));
        }
        return Sh.ofOwned(out);
    }

    private static Sh fieldWriteSharing(Sh sh, String receiver, String value) {
        Set<SharingPair> out = new LinkedHashSet<SharingPair>(sh.getPairs());
        out.add(new SharingPair(receiver, value));
        Set<String> rs = varsSharingWith(sh, receiver);
        Set<String> vs = varsSharingWith(sh, value);
        rs.add(receiver);
        vs.add(value);
        for (String r : rs) {
            for (String v : vs) out.add(new SharingPair(r, v));
        }
        return Sh.ofOwned(out);
    }

    /** Removes every sharing pair mentioning {@code v} (used when {@code v} dies). */
    private static Sh pruneVar(Sh sh, String v) {
        Set<SharingPair> keep = new LinkedHashSet<SharingPair>();
        for (SharingPair p : sh.getPairs()) {
            if (!p.a.equals(v) && !p.b.equals(v)) keep.add(p);
        }
        return Sh.ofOwned(keep);
    }

    public static Set<String> varsSharingWith(Sh sh, String v) {
        // Transitive sharing component of v over the symmetric pair relation. The
        // adjacency is built in a single pass and the BFS then visits only incident
        // edges — previously every frontier node re-scanned the whole pair set,
        // making this O(|frontier| × |pairs|) and dominating the whole-jar export.
        Map<String, List<String>> adj = adjacency(sh);
        Set<String> vars = new LinkedHashSet<String>();
        Deque<String> todo = new ArrayDeque<String>();
        vars.add(v);
        todo.add(v);
        while (!todo.isEmpty()) {
            String current = todo.poll();
            List<String> ns = adj.get(current);
            if (ns == null) continue;
            for (String next : ns) {
                if (vars.add(next)) todo.add(next);
            }
        }
        return vars;
    }

    /** Symmetric adjacency over the sharing pairs (self-pairs carry no edge). */
    private static Map<String, List<String>> adjacency(Sh sh) {
        Map<String, List<String>> adj = new HashMap<String, List<String>>();
        for (SharingPair p : sh.getPairs()) {
            if (p.a.equals(p.b)) continue;
            adj.computeIfAbsent(p.a, k -> new ArrayList<String>()).add(p.b);
            adj.computeIfAbsent(p.b, k -> new ArrayList<String>()).add(p.a);
        }
        return adj;
    }

    public static boolean shares(Sh sh, String a, String b) {
        return varsSharingWith(sh, a).contains(b);
    }

    /**
     * Whether {@code v} is a tracked reference in {@code sh} (it occurs in some
     * sharing pair — at least its self-pair). Untracked names must be treated as
     * <em>possibly sharing</em>, never as proven disjoint.
     */
    public static boolean isTracked(Sh sh, String v) {
        if (sh == null) return false;
        for (SharingPair p : sh.getPairs()) {
            if (p.a.equals(v) || p.b.equals(v)) return true;
        }
        return false;
    }

    private static Sh remap(Transfer out, int succLocals, int succStack) {
        List<String> actuals = new ArrayList<String>();
        List<String> canon = new ArrayList<String>();
        String[] stack = out.frame.stack.toArray(new String[0]);

        for (int i = 0; i < succLocals; i++) {
            actuals.add(i < out.frame.locals.size() ? out.frame.locals.get(i) : "0");
            canon.add("l" + i);
        }
        for (int i = 0; i < succStack; i++) {
            actuals.add(i < stack.length ? stack[i] : "0");
            canon.add("s" + i);
        }

        // The canonical pair (l_i/s_i, l_j/s_j) is kept exactly when the underlying
        // actuals share. Sharing is the transitive closure of out.sh, so two actuals
        // share iff they fall in the same connected component. Computing those
        // components once (union-find) collapses the inner O(n²) calls — each of
        // which previously recomputed a full transitive closure over the same out.sh —
        // into O(n²) representative comparisons, and accumulating into one set avoids
        // the per-pair full-set copy that repeated Sh.union incurred.
        Map<String, String> comp = components(out.sh);
        Set<SharingPair> result = new LinkedHashSet<SharingPair>();
        for (int i = 0; i < canon.size(); i++) {
            for (int j = i; j < canon.size(); j++) {
                String ai = actuals.get(i);
                String aj = actuals.get(j);
                if (sameComponent(comp, ai, aj)) {
                    result.add(new SharingPair(canon.get(i), canon.get(j)));
                }
            }
        }
        return Sh.ofOwned(result);
    }

    /** Union-find over the sharing pairs: maps every variable occurring in a pair to a
     *  canonical representative of its transitive sharing component. A variable absent
     *  from the map forms a singleton component (it shares only with itself). */
    private static Map<String, String> components(Sh sh) {
        Map<String, String> parent = new HashMap<String, String>();
        for (SharingPair p : sh.getPairs()) {
            union(parent, p.a, p.b);
        }
        // Flatten to representatives so lookups in sameComponent are O(1).
        Map<String, String> rep = new HashMap<String, String>();
        for (String v : parent.keySet()) rep.put(v, find(parent, v));
        return rep;
    }

    private static String find(Map<String, String> parent, String x) {
        String r = x;
        while (!r.equals(parent.getOrDefault(r, r))) r = parent.get(r);
        // Path compression.
        String c = x;
        while (!c.equals(r)) {
            String nxt = parent.get(c);
            parent.put(c, r);
            c = nxt;
        }
        return r;
    }

    private static void union(Map<String, String> parent, String a, String b) {
        parent.putIfAbsent(a, a);
        parent.putIfAbsent(b, b);
        String ra = find(parent, a), rb = find(parent, b);
        if (!ra.equals(rb)) parent.put(ra, rb);
    }

    /** Mirrors {@code varsSharingWith(sh, a).contains(b)} (reflexive, transitive). */
    private static boolean sameComponent(Map<String, String> comp, String a, String b) {
        if (a.equals(b)) return true;                 // reflexive: (v,v) always shares
        String ra = comp.get(a);
        return ra != null && ra.equals(comp.get(b));
    }

    private static int[] simulateCounts(List<BytecodeInstruction> instrs, int nLocals, int mStack) {
        for (BytecodeInstruction instr : instrs) {
            if (instr instanceof LoadInstruction) {
                int idx = ((LoadInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
                mStack++;
            } else if (instr instanceof StoreInstruction) {
                int idx = ((StoreInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof NewInstruction
                    || instr instanceof ConstInstruction
                    || instr instanceof DupInstruction) {
                mStack++;
            } else if (instr instanceof StackShuffleInstruction) {
                mStack += ((StackShuffleInstruction) instr).stackDelta();
            } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
                /* net 0 */
            } else if (instr instanceof CatchInstruction) {
                mStack = 1;
            } else if (instr instanceof PopInstruction) {
                mStack = Math.max(0, mStack - ((PopInstruction) instr).getCount());
            } else if (instr instanceof PutFieldInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof AddInstruction || instr instanceof SubInstruction || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IncInstruction) {
                int idx = ((IncInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
            } else if (instr instanceof IfEqOfTypeInstruction
                    || instr instanceof IfNeOfTypeInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IfCmpInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof ArrayLengthInstruction) {
                /* net 0 */
            } else if (instr instanceof NewArrayInstruction) {
                mStack = Math.max(0, mStack - ((NewArrayInstruction) instr).getDimensions() + 1);
            } else if (instr instanceof ArrayLoadInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof ArrayStoreInstruction) {
                mStack = Math.max(0, mStack - 3);
            } else if (instr instanceof GetStaticInstruction) {
                mStack++;
            } else if (instr instanceof PutStaticInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                mStack = Math.max(0, mStack - call.getActualCount());
                if (!"void".equals(call.getReturnType())) mStack++;
            }
        }
        return new int[]{nLocals, mStack};
    }

    public static final class Result {
        private final Map<BasicBlock, Sh> entrySharing;
        private final Map<BasicBlock, List<Sh>> beforeInstruction;
        private final Map<BasicBlock, List<Sh>> afterInstruction;
        private final Map<BasicBlock, List<Set<String>>> fieldWriteAffected;
        private final Map<BasicBlock, List<Boolean>> valueSharesRecv;

        private Result(Map<BasicBlock, Sh> entrySharing,
                       Map<BasicBlock, List<Sh>> beforeInstruction,
                       Map<BasicBlock, List<Sh>> afterInstruction,
                       Map<BasicBlock, List<Set<String>>> fieldWriteAffected,
                       Map<BasicBlock, List<Boolean>> valueSharesRecv) {
            this.entrySharing = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, Sh>(entrySharing));
            this.beforeInstruction = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<Sh>>(beforeInstruction));
            this.afterInstruction = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<Sh>>(afterInstruction));
            this.fieldWriteAffected = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<Set<String>>>(fieldWriteAffected));
            this.valueSharesRecv = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<Boolean>>(valueSharesRecv));
        }

        static Result empty() {
            return new Result(Collections.<BasicBlock, Sh>emptyMap(),
                    Collections.<BasicBlock, List<Sh>>emptyMap(),
                    Collections.<BasicBlock, List<Sh>>emptyMap(),
                    Collections.<BasicBlock, List<Set<String>>>emptyMap(),
                    Collections.<BasicBlock, List<Boolean>>emptyMap());
        }

        /**
         * For the {@code putfield} at {@code (block, instructionIndex)}, whether the stored
         * value may-share the receiver (the self-cycle precondition). {@code true}
         * (conservative) for any non-putfield instruction or when unavailable.
         */
        public boolean valueMayShareReceiver(BasicBlock block, int instructionIndex) {
            List<Boolean> states = valueSharesRecv.get(block);
            if (states == null || instructionIndex < 0 || instructionIndex >= states.size()) {
                return true;
            }
            return states.get(instructionIndex).booleanValue();
        }

        public Sh entrySharing(BasicBlock block) {
            Sh sh = entrySharing.get(block);
            return sh == null ? Sh.empty() : sh;
        }

        public Sh before(BasicBlock block, int instructionIndex) {
            List<Sh> states = beforeInstruction.get(block);
            if (states == null || instructionIndex < 0 || instructionIndex >= states.size()) {
                return entrySharing(block);
            }
            return states.get(instructionIndex);
        }

        public Sh after(BasicBlock block, int instructionIndex) {
            List<Sh> states = afterInstruction.get(block);
            if (states == null || instructionIndex < 0 || instructionIndex >= states.size()) {
                return before(block, instructionIndex);
            }
            return states.get(instructionIndex);
        }

        public Set<String> fieldWriteAffected(BasicBlock block, int instructionIndex) {
            List<Set<String>> states = fieldWriteAffected.get(block);
            if (states == null || instructionIndex < 0 || instructionIndex >= states.size()) {
                return Collections.emptySet();
            }
            return states.get(instructionIndex);
        }
    }

    private static final class Transfer {
        final Frame frame;
        final Sh sh;

        Transfer(Frame frame, Sh sh) {
            this.frame = frame;
            this.sh = sh;
        }
    }

    private static final class Frame {
        final List<String> locals = new ArrayList<String>();
        final Deque<String> stack = new ArrayDeque<String>();
        int fresh;

        Frame(int nLocals, int mStack) {
            for (int i = 0; i < nLocals; i++) locals.add("l" + i);
            for (int i = 0; i < mStack; i++) stack.addLast("s" + i);
        }

        String fresh() {
            return "t" + fresh++;
        }
    }
}
