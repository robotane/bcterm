package fr.univreunion.bcterm.loader;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Hoist a loop-invariant static int field into a synthetic local (precision, not
 * soundness). A {@code getstatic} of an int has no path length, so every read was a
 * FRESH free value: a loop ceiling like {@code i < BOUND} carried no stable bound,
 * so the exit became a nondeterministic branch and the counter incremented without a
 * decreasing measure — RaTI (soundly) reported UNKNOWN. KnapsackDP's nested DP loops
 * (bounded by the static fields {@code weightmax}/{@code nbObjects}) are exactly this
 * shape, and were the only corpus case cTI "won".
 *
 * <p>When a static int field {@code C.f} is provably not written during a method's
 * execution — no {@code putstatic C.f} in the method nor in any in-program method it
 * transitively calls (a {@code <clinit>} write happens once at class-init, before the
 * body, so it is excluded; an external callee cannot name a program-private static) —
 * its value is constant throughout the method. We capture it once into a fresh local
 * at entry and replace every read with a load of that local: the bound {@code i < f}
 * then yields the rank {@code f - i}. When the field MAY be written within the method
 * (e.g. the loop body mutates it), it stays a free read (sound, the loop is genuinely
 * not rankable on that variable).
 */
final class StaticInvariantHoisting {

    private StaticInvariantHoisting() { }

    /** Category-1 integer field descriptors path-length models as a plain int. */
    private static boolean isIntDesc(String desc) {
        return "I".equals(desc) || "Z".equals(desc) || "B".equals(desc)
                || "C".equals(desc) || "S".equals(desc);
    }

    static void apply(Program program) {
        List<Method> methods = new ArrayList<>(program.getMethods().values());

        // 1. Direct writers per field, EXCLUDING <clinit> (its writes run once at
        //    class init, never interleaved with a normal method's loop iterations).
        Map<String, Set<Method>> writers = new HashMap<>();
        for (Method m : methods) {
            if ("<clinit>".equals(m.getName())) continue;
            for (BasicBlock b : m.getCfg().getBlocks()) {
                for (BytecodeInstruction in : b.getInstructions()) {
                    if (in instanceof PutStaticInstruction) {
                        String k = ((PutStaticInstruction) in).fieldKey();
                        if (k != null) writers.computeIfAbsent(k, x -> new LinkedHashSet<>()).add(m);
                    }
                }
            }
        }
        if (writers.isEmpty() && !anyReadableStatic(methods)) return;

        // 2. Reverse call graph (callee -> callers) over in-program edges, so a field
        //    written deep in a call chain disqualifies every transitive caller.
        Map<Method, Set<Method>> callers = reverseCallGraph(program, methods);

        // 3. mayWrite(f): the writers plus everyone who can reach one (forward) — i.e.
        //    the backward closure of writers(f) over the reverse edges.
        Map<String, Set<Method>> mayWrite = new HashMap<>();
        for (Map.Entry<String, Set<Method>> e : writers.entrySet()) {
            mayWrite.put(e.getKey(), backwardClosure(e.getValue(), callers));
        }

        // 4. Rewrite each method: capture every eligible field once, replace its reads.
        for (Method m : methods) {
            if ("<clinit>".equals(m.getName()) || m.getStartBlock() == null) continue;
            rewriteMethod(m, mayWrite);
        }
    }

    private static boolean anyReadableStatic(List<Method> methods) {
        for (Method m : methods) {
            for (BasicBlock b : m.getCfg().getBlocks()) {
                for (BytecodeInstruction in : b.getInstructions()) {
                    if (in instanceof GetStaticInstruction
                            && ((GetStaticInstruction) in).isPrimitive()
                            && isIntDesc(((GetStaticInstruction) in).getDesc())) return true;
                }
            }
        }
        return false;
    }

    private static Map<Method, Set<Method>> reverseCallGraph(Program program, List<Method> methods) {
        Map<Method, Set<Method>> callers = new HashMap<>();
        for (Method m : methods) {
            for (BasicBlock b : m.getCfg().getBlocks()) {
                for (BytecodeInstruction in : b.getInstructions()) {
                    if (!(in instanceof CallInstruction)) continue;
                    for (Method callee : calleesOf(program, (CallInstruction) in)) {
                        callers.computeIfAbsent(callee, x -> new LinkedHashSet<>()).add(m);
                    }
                }
            }
        }
        return callers;
    }

    /** Every in-program method a call could dispatch to (over-approx = sound). */
    private static Set<Method> calleesOf(Program program, CallInstruction call) {
        Set<Method> out = new LinkedHashSet<>();
        Method direct = program.resolve(call.getImplementationClasses(),
                call.getMethodName(), call.getSignature());
        if (direct != null) out.add(direct);
        if (call.isVirtual() && !call.getImplementationClasses().isEmpty()) {
            String staticType = call.getImplementationClasses().get(0);
            out.addAll(program.concreteImplementations(staticType, call.getMethodName(), call.getSignature()));
            out.addAll(program.lambdaImplementationsFor(staticType, call.getMethodName(), call.getSignature()));
        }
        return out;
    }

    private static Set<Method> backwardClosure(Set<Method> seeds, Map<Method, Set<Method>> callers) {
        Set<Method> reached = new LinkedHashSet<>(seeds);
        Deque<Method> work = new ArrayDeque<>(seeds);
        while (!work.isEmpty()) {
            Method m = work.poll();
            for (Method caller : callers.getOrDefault(m, java.util.Collections.emptySet())) {
                if (reached.add(caller)) work.add(caller);
            }
        }
        return reached;
    }

    private static void rewriteMethod(Method m, Map<String, Set<Method>> mayWrite) {
        // Eligible fields: int statics READ in m that m cannot write (directly or via
        // any callee). Keep one sample read for the field's owner/name/desc.
        Map<String, GetStaticInstruction> eligible = new LinkedHashMap<>();
        int maxSlot = paramSlots(m) - 1;
        for (BasicBlock b : m.getCfg().getBlocks()) {
            for (BytecodeInstruction in : b.getInstructions()) {
                if (in instanceof LoadInstruction) maxSlot = Math.max(maxSlot, ((LoadInstruction) in).getIndex());
                else if (in instanceof StoreInstruction) maxSlot = Math.max(maxSlot, ((StoreInstruction) in).getIndex());
                else if (in instanceof IncInstruction) maxSlot = Math.max(maxSlot, ((IncInstruction) in).getIndex());
                else if (in instanceof GetStaticInstruction) {
                    GetStaticInstruction g = (GetStaticInstruction) in;
                    String k = g.fieldKey();
                    if (k == null || !g.isPrimitive() || !isIntDesc(g.getDesc())) continue;
                    Set<Method> w = mayWrite.get(k);
                    if (w != null && w.contains(m)) continue;     // field may change in m → keep free
                    eligible.putIfAbsent(k, g);
                }
            }
        }
        if (eligible.isEmpty()) return;

        // Assign a fresh local slot per eligible field (above every slot m touches).
        Map<String, Integer> slotOf = new LinkedHashMap<>();
        int next = maxSlot + 1;
        for (String k : eligible.keySet()) slotOf.put(k, next++);

        // Replace every eligible read with a load of its captured slot.
        for (BasicBlock b : m.getCfg().getBlocks()) {
            List<BytecodeInstruction> out = new ArrayList<>();
            for (BytecodeInstruction in : b.getInstructions()) {
                if (in instanceof GetStaticInstruction) {
                    String k = ((GetStaticInstruction) in).fieldKey();
                    Integer slot = k == null ? null : slotOf.get(k);
                    if (slot != null) { out.add(new LoadInstruction(slot)); continue; }
                }
                out.add(in);
            }
            b.replaceInstructions(out);
        }

        // Capture each field once at entry: getstatic; store slot (deterministic order).
        BasicBlock entry = m.getStartBlock();
        List<BytecodeInstruction> head = new ArrayList<>();
        for (String k : new TreeSet<>(slotOf.keySet())) {
            GetStaticInstruction sample = eligible.get(k);
            head.add(new GetStaticInstruction(true, sample.getOwner(), sample.getName(), sample.getDesc()));
            head.add(new StoreInstruction(slotOf.get(k)));
        }
        head.addAll(entry.getInstructions());
        entry.replaceInstructions(head);
    }

    /** Parameter (+ receiver) slot count, mirroring the path-length entry frame width. */
    private static int paramSlots(Method m) {
        String sig = m.getSignature();
        int slots = m.isStatic() ? 0 : 1;
        if (sig != null) {
            int open = sig.indexOf('('), close = sig.indexOf(')');
            if (open >= 0 && close > open + 1) {
                for (String p : sig.substring(open + 1, close).split(",")) {
                    String t = p.trim();
                    if (!t.isEmpty()) slots += ("long".equals(t) || "double".equals(t)) ? 2 : 1;
                }
            }
        }
        return slots;
    }
}
