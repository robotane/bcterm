package fr.univreunion.bcterm.analysis.pathlength;

import java.util.HashMap;
import java.util.Map;
import java.util.Stack;

/**
 * Abstract state for the path-length analysis.
 *
 * Maps each program variable (local variable "l0", "l1", ... and stack slot
 * "s0", "s1", ...) to its abstract path-length value.
 * Variables absent from the map are implicitly 0.
 */
public class PathLengthState {

    private final Map<String, PathLengthValue> pathLengths;
    private final Stack<String> abstractStack;

    public PathLengthState() {
        this.pathLengths  = new HashMap<>();
        this.abstractStack = new Stack<>();
    }

    public PathLengthState(PathLengthState other) {
        this.pathLengths  = new HashMap<>(other.pathLengths);
        this.abstractStack = new Stack<>();
        this.abstractStack.addAll(other.abstractStack);
    }

    public PathLengthValue getPathLength(String var) {
        return pathLengths.getOrDefault(var, PathLengthValue.ZERO);
    }

    public void setPathLength(String var, PathLengthValue value) {
        pathLengths.put(var, value);
    }

    public void removePathLength(String var) {
        pathLengths.remove(var);
    }

    public Map<String, PathLengthValue> getPathLengths() {
        return new HashMap<>(pathLengths);
    }

    // ---- Abstract stack ------------------------------------------------

    public void pushToStack(String var) {
        abstractStack.push(var);
    }

    public String popFromStack() {
        if (abstractStack.isEmpty())
            throw new IllegalStateException("Cannot pop from empty abstract stack");
        return abstractStack.pop();
    }

    public String peekStack() {
        if (abstractStack.isEmpty())
            throw new IllegalStateException("Cannot peek empty abstract stack");
        return abstractStack.peek();
    }

    public int getStackSize() {
        return abstractStack.size();
    }

    public boolean isStackEmpty() {
        return abstractStack.isEmpty();
    }

    // ---- Lattice operations -------------------------------------------

    public PathLengthState copy() {
        return new PathLengthState(this);
    }

    public void reset() {
        pathLengths.clear();
        abstractStack.clear();
    }

    /**
     * LUB = component-wise max over all variables.
     * Stack entries are merged by inclusion.
     */
    public PathLengthState union(PathLengthState other) {
        PathLengthState result = new PathLengthState();

        for (Map.Entry<String, PathLengthValue> e : this.pathLengths.entrySet())
            result.pathLengths.put(e.getKey(), e.getValue());

        for (Map.Entry<String, PathLengthValue> e : other.pathLengths.entrySet()) {
            PathLengthValue existing = result.pathLengths.get(e.getKey());
            result.pathLengths.put(e.getKey(),
                    existing == null ? e.getValue() : existing.lub(e.getValue()));
        }

        result.abstractStack.addAll(this.abstractStack);
        for (String var : other.abstractStack)
            if (!result.abstractStack.contains(var))
                result.abstractStack.add(var);

        return result;
    }

    // ---- Formatting ---------------------------------------------------

    public String formatForLabel() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, PathLengthValue> e : pathLengths.entrySet()) {
            if (!first) sb.append(", ");
            sb.append(e.getKey()).append(":").append(e.getValue());
            first = false;
        }
        return sb.append("}").toString();
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof PathLengthState)) return false;
        PathLengthState other = (PathLengthState) obj;
        return pathLengths.equals(other.pathLengths)
                && abstractStack.equals(other.abstractStack);
    }

    @Override
    public int hashCode() {
        return pathLengths.hashCode() * 31 + abstractStack.hashCode();
    }

    @Override
    public String toString() {
        return "PathLengthState{" + formatForLabel() + ", stack=" + abstractStack + "}";
    }
}
