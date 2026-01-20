package fr.univreunion.bcterm.bytecode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code call κ_1.m(t_1…t_p):t, …, κ_n.m(t_1…t_p):t} — virtual call with
 * potentially multiple receiver classes.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77; arc rules #14 (single-target
 * call) and #16–#18 (Fig 5) for parameter-passing, return-value, and
 * side-effect propagation in a 2-1 setting.
 *
 * <p>Path-length call composition is given by Spoto-Mesnard-Payet TOPLAS 2010
 * Def 43 (call assembly: {@code args^PL ; select^PL ; makescope^PL}) and the
 * {@code extend^PL} of Def 44 — to be implemented in Phase 4.
 *
 * <p>The constructor accepts the legacy call-string format used by the
 * importer:
 * {@code "ClassName.methodName(params):returnType[,ClassName2.methodName(…):…]"}.
 * Signature parsing is lazy — Phase 0 only needs the structural data; the
 * analyses (Phase 1+) will use the parsed fields.
 */
public final class CallInstruction extends BytecodeInstruction {

    private final String callString;
    private final List<String> implementationClasses;
    private final String methodName;
    private final String signature;
    /** {@code true} for {@code invokestatic} — no receiver, so it consumes only {@code p} stack slots. */
    private final boolean isStatic;
    /** {@code true} for {@code invokevirtual}/{@code invokeinterface} — runtime dispatch (CHA applies). */
    private final boolean virtual;

    /**
     * When the receiver is a closure whose implementation method was resolved by the
     * intra-procedural lambda points-to ({@code LambdaLinks}, audit 1b), the exact
     * {@code lambda$X$N} / method-reference body this functional-interface call
     * dispatches to: {@code [ownerInternal, name, signature]} in BCTerm form. Null
     * unless the closure identity is unambiguous at this site. The resolver uses it
     * for a single precise divergent edge instead of the CHA over-approximation.
     */
    private String[] lambdaImpl;

    public CallInstruction(String callString) {
        this(callString, false, false);
    }

    public CallInstruction(String callString, boolean isStatic) {
        this(callString, isStatic, false);
    }

    public CallInstruction(String callString, boolean isStatic, boolean virtual) {
        this.callString = callString;
        this.isStatic = isStatic;
        this.virtual = virtual;
        this.implementationClasses = new ArrayList<>();

        String firstMethodName = null;
        String firstSignature = null;
        for (String impl : splitImplementations(callString)) {
            int dot = impl.indexOf('.');
            int paren = impl.indexOf('(');
            if (dot < 0 || paren < 0) {
                continue;
            }
            implementationClasses.add(impl.substring(0, dot));
            if (firstMethodName == null) {
                firstMethodName = impl.substring(dot + 1, paren);
                firstSignature = impl.substring(paren);
            }
        }
        this.methodName = firstMethodName;
        this.signature = firstSignature;
    }

    private static List<String> splitImplementations(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') {
                depth++;
                cur.append(c);
            } else if (c == ')') {
                depth--;
                cur.append(c);
            } else if (c == ',' && depth == 0) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            out.add(cur.toString().trim());
        }
        return out;
    }

    public String getCallString() {
        return callString;
    }

    /** Receiver classes κ_1, …, κ_n (immutable view). */
    public List<String> getImplementationClasses() {
        return Collections.unmodifiableList(implementationClasses);
    }

    public String getMethodName() {
        return methodName;
    }

    /** Signature substring, e.g. {@code "(int,Object):boolean"}. */
    public String getSignature() {
        return signature;
    }

    /** {@code true} for {@code invokestatic}: the call has no receiver operand. */
    public boolean isStatic() {
        return isStatic;
    }

    /** {@code true} for a dynamically-dispatched call ({@code invokevirtual}/{@code invokeinterface}). */
    public boolean isVirtual() {
        return virtual;
    }

    /**
     * Pin this functional-interface call to the closure body its receiver provably
     * holds (audit 1b). {@code owner} is the internal class name, {@code signature}
     * the BCTerm form (e.g. {@code "(int):int"}).
     */
    public void setLambdaImpl(String owner, String name, String signature) {
        this.lambdaImpl = new String[] { owner, name, signature };
    }

    /** The resolved closure body {@code [ownerInternal, name, signature]}, or {@code null}. */
    public String[] getLambdaImpl() {
        return lambdaImpl;
    }

    /**
     * Number of operand-stack slots the call consumes: {@code p} formal parameters
     * plus one receiver, unless the call is {@code static} (no receiver). This is the
     * value the abstract stack must pop — using {@code p+1} for a static call shifts
     * every later slot by one and corrupts the model.
     */
    public int getActualCount() {
        return getParameterCount() + (isStatic ? 0 : 1);
    }

    /** Number of formal parameters {@code p} (excludes the receiver). */
    public int getParameterCount() {
        if (signature == null) {
            return 0;
        }
        int open = signature.indexOf('(');
        int close = signature.indexOf(')');
        if (open < 0 || close < 0 || close <= open + 1) {
            return 0;
        }
        String params = signature.substring(open + 1, close).trim();
        if (params.isEmpty()) {
            return 0;
        }
        int count = 1;
        for (int i = 0; i < params.length(); i++) {
            if (params.charAt(i) == ',') {
                count++;
            }
        }
        return count;
    }

    /**
     * The callee JVM local slot each actual lands in at the callee's entry, in
     * operand-stack order (receiver first unless {@code static}). A category-2
     * parameter ({@code long}/{@code double}) occupies <em>two</em> JVM local slots,
     * so it widens the running offset by 2 and shifts every later parameter — the
     * path-length model still passes one actual per parameter (a cat-2 value is one
     * abstract stack element), but the callee body addresses its locals by raw JVM
     * slot index. Binding actual {@code k} positionally to local {@code k} (ignoring
     * cat-2 widths) routes a reference parameter after a {@code long}/{@code double}
     * to the wrong slot (audit U5).
     *
     * <p>Example: static {@code spin(long pad, Node n)} → {@code [0, 2]} ({@code pad}
     * at slots 0–1, {@code n} at slot 2). Instance {@code m(long x, Node b)} →
     * {@code [0, 1, 3]} (receiver 0, {@code x} 1–2, {@code b} 3).
     */
    public int[] calleeArgSlots() {
        int[] slots = new int[getActualCount()];
        int slot = 0;
        int j = 0;
        if (!isStatic) {                 // receiver occupies one slot
            slots[j++] = slot;
            slot += 1;
        }
        for (String type : parameterTypes()) {
            slots[j++] = slot;
            slot += isCategory2(type) ? 2 : 1;
        }
        return slots;
    }

    /** Simple parameter type names in declaration order (empty if none / unknown). */
    private List<String> parameterTypes() {
        List<String> types = new ArrayList<>();
        if (signature == null) return types;
        int open = signature.indexOf('(');
        int close = signature.indexOf(')');
        if (open < 0 || close < 0 || close <= open + 1) return types;
        for (String t : signature.substring(open + 1, close).split(",")) {
            String s = t.trim();
            if (!s.isEmpty()) types.add(s);
        }
        return types;
    }

    /**
     * Whether a parameter type occupies two JVM local slots. Only the scalar
     * {@code long}/{@code double} are category-2; their array forms ({@code long[]},
     * {@code double[]}) are references (one slot).
     */
    private static boolean isCategory2(String type) {
        return "long".equals(type) || "double".equals(type);
    }

    /** Return type {@code t} (e.g. {@code "void"}, {@code "int"}, a class name). */
    public String getReturnType() {
        if (signature == null) {
            return "void";
        }
        int colon = signature.lastIndexOf(':');
        return colon < 0 ? "void" : signature.substring(colon + 1).trim();
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("call ");
        boolean first = true;
        for (String cls : implementationClasses) {
            if (!first) {
                sb.append(", ");
            }
            sb.append(cls).append('.').append(methodName).append(signature);
            first = false;
        }
        return sb.toString();
    }
}
