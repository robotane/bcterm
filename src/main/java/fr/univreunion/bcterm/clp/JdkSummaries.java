package fr.univreunion.bcterm.clp;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.bytecode.CallInstruction;

/**
 * Hand-authored path-length summaries for selected JDK library methods that
 * BCTerm cannot analyse because their bytecode is not loaded (whole-jar runs do
 * not include {@code rt.jar}). Without a summary an external callee falls back
 * to {@code ⊤} ({@link PLPolyhedron#top}) — the return value and every receiver
 * effect unconstrained — which is sound but leaves the common library-driven
 * loops unrankable. These summaries restore just enough of the missing relation
 * to rank those loops, while staying a sound over-approximation.
 *
 * <p><b>Scope (deliberately narrow).</b> Only methods whose termination
 * contribution is unconditionally sound under a standard, documented modelling
 * assumption are summarised here. In particular this does <em>not</em> attempt
 * to relate {@code Collection.size()} to its receiver: for an array-backed
 * {@code ArrayList} the element count is unrelated to the receiver's
 * pointer-chain depth (the path-length measure), so bounding an index loop
 * {@code for (i=0; i<xs.size(); i++)} by the receiver's path length would risk a
 * false {@code TERMINATES}. Such loops are left soundly {@code UNKNOWN}.
 *
 * <p>The single entry recognised today is {@code Iterator.next()} — see
 * {@link PLPolyhedron#strictlyDecreasingReceiver()} for the well-founded model
 * and its (explicit) finiteness assumption.
 */
public final class JdkSummaries {

    private JdkSummaries() {}

    /**
     * A synthetic body summary for {@code call} if it is a recognised JDK
     * library method, else {@code null} (callers then keep their conservative
     * {@code ⊤} fallback). The shape matches what {@code extend^PL} expects of a
     * loaded callee summary ({@code PL_{p+1,0 → ·,so_c}}), so it slots into the
     * existing call-composition path unchanged.
     */
    public static PLPolyhedron summaryFor(CallInstruction call) {
        if (call == null || call.isStatic()) return null;
        // Iterator.next(): no parameters (receiver only), value-returning.
        if ("next".equals(call.getMethodName())
                && call.getParameterCount() == 0
                && !"void".equals(call.getReturnType())
                && isIteratorType(call)) {
            return PLPolyhedron.strictlyDecreasingReceiver();
        }
        return null;
    }

    /**
     * The callee parameters a recognised JDK method may mutate (its
     * caller-reachable heap), or {@code null} when the method is not recognised
     * (the caller then keeps the conservative "every actual may be mutated").
     * This drives the {@code US/UL} preservation of {@code extend^PL}: declaring
     * a pure observer's mutation set empty lets every caller local keep its path
     * length across the call, which is what stops a loop's iterator/counter local
     * from being havoced at each library call in the loop body.
     *
     * <ul>
     *   <li>{@code Iterator.next()} → {@code {0}} (receiver only): matches the
     *       synthetic decrease of {@link #summaryFor}, so {@code MSA-out} carries
     *       it onto the caller's iterator variable.</li>
     *   <li>recognised pure observers ({@code size}, {@code get}, {@code hasNext},
     *       {@code intValue}, …) → {@code {}} (mutate nothing).</li>
     * </ul>
     *
     * <p>Sound because each listed method genuinely leaves its receiver's reachable
     * structure unchanged. {@code previous()} is deliberately absent: modelling it
     * as decreasing the same measure as {@code next()} would let a {@code next();
     * previous()} loop pump the measure and falsely prove termination.
     */
    public static Set<Integer> modifiedParams(CallInstruction call) {
        if (call == null || call.isStatic()) return null;
        String m = call.getMethodName();
        if ("next".equals(m) && isIteratorType(call)) {
            return Collections.singleton(Integer.valueOf(0));
        }
        if (isPureObserver(call)) return Collections.emptySet();
        return null;
    }

    /** Non-mutating reader methods on JDK collection / boxing / string types. */
    private static final Set<String> PURE_OBSERVERS = new HashSet<String>(Arrays.asList(
            "size", "isEmpty", "get", "getFirst", "getLast", "peek", "peekFirst",
            "peekLast", "element", "contains", "containsKey", "containsValue",
            "indexOf", "lastIndexOf", "iterator", "listIterator", "hasNext",
            "hasPrevious", "keySet", "values", "entrySet", "toArray", "length",
            "charAt", "intValue", "longValue", "doubleValue", "floatValue",
            "shortValue", "byteValue", "booleanValue", "charValue"));

    /** A recognised pure-observer call: a whitelisted name on a {@code java.*} owner. */
    private static boolean isPureObserver(CallInstruction call) {
        if (!PURE_OBSERVERS.contains(call.getMethodName())) return false;
        for (String owner : call.getImplementationClasses()) {
            String o = owner.replace('/', '.');
            if (o.startsWith("java.util.") || o.startsWith("java.lang.")) return true;
        }
        return false;
    }

    /**
     * Whether the call's declared receiver type is one of the finite-collection
     * iterator interfaces. {@code invokeinterface} preserves the static interface
     * type ({@code java.util.Iterator}/{@code ListIterator}), so matching it
     * exactly avoids attributing the finite-iterator model to an unrelated
     * user-defined {@code next()} or an adversarial infinite iterator.
     */
    private static boolean isIteratorType(CallInstruction call) {
        for (String owner : call.getImplementationClasses()) {
            String o = owner.replace('/', '.');
            if (o.equals("java.util.Iterator") || o.equals("java.util.ListIterator")) {
                return true;
            }
        }
        return false;
    }
}
