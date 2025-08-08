package fr.univreunion.bcterm.program;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * A whole program: a set of methods identified by their qualified name
 * ({@code Class.method(signature)}).
 *
 * <p>The legacy operational {@code execute} entry-points are gone — see
 * {@link Method} for the rationale. Analyses are kicked off from the
 * {@link fr.univreunion.bcterm.denotational.InterpretationFixpoint} of each
 * analysis, parameterised by this {@code Program} as their source of method
 * bodies.
 */
public final class Program {

    private final String name;
    private final Map<String, Method> methods = new LinkedHashMap<>();
    private String mainMethodName;

    public Program(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public Map<String, Method> getMethods() {
        return methods;
    }

    public Set<String> getMethodNames() {
        return methods.keySet();
    }

    public Method getMethod(String methodName) {
        Method m = methods.get(methodName);
        if (m == null) {
            throw new IllegalArgumentException("Method " + methodName + " does not exist in program " + name);
        }
        return m;
    }

    public String getMainMethodName() {
        return mainMethodName;
    }

    public void setMainMethodName(String methodName) {
        if (!methods.containsKey(methodName)) {
            throw new IllegalArgumentException("Method " + methodName + " does not exist in program " + name);
        }
        this.mainMethodName = methodName;
    }

    public void addMethod(Method method) {
        method.setProgram(this);
        methods.put(method.getName(), method);
        if (mainMethodName == null) {
            mainMethodName = method.getName();
        }
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("Program: ").append(name).append('\n');
        for (Method m : methods.values()) {
            sb.append("  ").append(m).append('\n');
        }
        return sb.toString();
    }
}
