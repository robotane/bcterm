package fr.univreunion.bcterm.bytecode;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Heap-mutation policy for calls into <em>unloaded</em> JDK library methods
 * ({@code java.util.*} / {@code java.lang.*}), shared by every analysis that has
 * to over-approximate an external callee's effect on its caller's reachable heap.
 *
 * <p>Without this whitelist an external callee is modelled as "may mutate every
 * actual" — the only sound default when nothing is known. That default is correct
 * but coarse: a loop whose body calls a pure observer on a cursor (e.g.
 * {@code cur.data.getClass()}, {@code cur.data.equals(key)}) would see the cursor
 * spuriously havoced at the call, losing the very path-length decrease that proves
 * the loop terminates. Declaring the genuinely non-mutating library methods here
 * lets both the cyclicity/mutation analysis ({@code CyclicityEffects}) and the
 * path-length call composition ({@code JdkSummaries} / {@code extend^PL}) keep the
 * caller's survivors across such a call — from a single source of truth, so the
 * two never drift (audit A1).
 *
 * <p>Lives in {@code bytecode} (depending only on {@link CallInstruction}) so the
 * {@code analysis} and {@code clp} layers can both consume it without inverting
 * their dependency direction.
 */
public final class JdkCallEffects {

    private JdkCallEffects() {}

    /** Non-mutating reader methods on JDK collection / boxing / string types. */
    private static final Set<String> PURE_OBSERVERS = new HashSet<String>(Arrays.asList(
            // Object-contract methods that never mutate their receiver/arguments.
            "getClass", "hashCode", "equals", "compareTo",
            // Collection / boxing / string observers.
            "size", "isEmpty", "get", "getFirst", "getLast", "peek", "peekFirst",
            "peekLast", "element", "contains", "containsKey", "containsValue",
            "indexOf", "lastIndexOf", "iterator", "listIterator", "hasNext",
            "hasPrevious", "keySet", "values", "entrySet", "toArray", "length",
            "charAt", "intValue", "longValue", "doubleValue", "floatValue",
            "shortValue", "byteValue", "booleanValue", "charValue"));

    /**
     * The callee parameters a recognised JDK method may mutate (its
     * caller-reachable heap), or {@code null} when the method is not recognised
     * (the caller then keeps the conservative "every actual may be mutated").
     *
     * <ul>
     *   <li>{@code Iterator.next()} → {@code {0}} (receiver only).</li>
     *   <li>recognised pure observers (and the {@code Object}-contract methods
     *       {@code getClass}/{@code hashCode}/{@code equals}/{@code compareTo} on a
     *       {@code java.*} owner) → {@code {}} (mutate nothing).</li>
     * </ul>
     *
     * <p>Sound because each listed method genuinely leaves its receiver's reachable
     * structure unchanged. {@code previous()} is deliberately absent: modelling it
     * as decreasing the same measure as {@code next()} would let a {@code next();
     * previous()} loop pump the measure and falsely prove termination.
     */
    public static Set<Integer> modifiedParams(CallInstruction call) {
        if (call == null || call.isStatic()) return null;
        if ("next".equals(call.getMethodName()) && isIteratorType(call)) {
            return Collections.singleton(Integer.valueOf(0));
        }
        if (isPureObserver(call)) return Collections.emptySet();
        return null;
    }

    /** A recognised pure-observer call: a whitelisted name on a {@code java.*} owner. */
    public static boolean isPureObserver(CallInstruction call) {
        if (call == null || !PURE_OBSERVERS.contains(call.getMethodName())) return false;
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
    public static boolean isIteratorType(CallInstruction call) {
        if (call == null) return false;
        for (String owner : call.getImplementationClasses()) {
            String o = owner.replace('/', '.');
            if (o.equals("java.util.Iterator") || o.equals("java.util.ListIterator")) {
                return true;
            }
        }
        return false;
    }
}
