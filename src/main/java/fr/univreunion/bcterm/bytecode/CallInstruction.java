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
