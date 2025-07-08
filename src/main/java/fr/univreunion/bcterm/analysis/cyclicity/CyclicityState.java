package fr.univreunion.bcterm.analysis.cyclicity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Stack;

import fr.univreunion.bcterm.analysis.fixpoint.StackFrameState;
import fr.univreunion.bcterm.analysis.fixpoint.StackFrameMerge;

public class CyclicityState implements StackFrameState {
    private final Set<CyclicVariable> possiblyCyclicVariables;
    private final Stack<String> abstractStack;
    /** Declared type per local variable, populated at method entry for NC_τ filtering. */
    private final Map<String, String> localTypes;

    public CyclicityState() {
        this.possiblyCyclicVariables = new HashSet<>();
        this.abstractStack = new Stack<>();
        this.localTypes = new HashMap<>();
    }

    public CyclicityState(CyclicityState other) {
        this.possiblyCyclicVariables = new HashSet<>(other.possiblyCyclicVariables);
        this.abstractStack = new Stack<>();
        this.abstractStack.addAll(other.abstractStack);
        this.localTypes = new HashMap<>(other.localTypes);
    }

    /**
     * Factory for a method entry state that records declared parameter types for NC_τ filtering.
     * Parses the signature "(Type1,Type2,...):ReturnType"; l0 is 'this' (always a reference).
     */
    public static CyclicityState forMethodEntry(String signature) {
        CyclicityState state = new CyclicityState();
        if (signature == null) return state;
        int start = signature.indexOf('(');
        int end = signature.indexOf(')');
        if (start < 0 || end <= start + 1) return state;
        String paramStr = signature.substring(start + 1, end);
        String[] params = paramStr.split(",");
        for (int i = 0; i < params.length; i++) {
            String type = params[i].trim();
            if (!type.isEmpty()) {
                state.localTypes.put("l" + (i + 1), type);
            }
        }
        return state;
    }

    /** Associates a declared type with a local variable for NC_τ filtering. */
    public void setLocalType(String variable, String type) {
        localTypes.put(variable, type);
    }

    /** Returns the declared type of a local variable, or null if unknown. */
    public String getLocalType(String variable) {
        return localTypes.get(variable);
    }

    public void addPossiblyCyclic(String variable) {
        possiblyCyclicVariables.add(new CyclicVariable(variable));
    }

    public void removePossiblyCyclic(String variable) {
        possiblyCyclicVariables.remove(new CyclicVariable(variable));
    }

    /**
     * Marks a variable as definitely non-cyclic (removes from possibly-cyclic set).
     * TODO GAP 1: populate this at method entry for variables whose declared type is in NC_τ
     * (Definition 10, Rossignoli & Spoto VMCAI 2006). Requires declared-type info per local.
     */
    public void markDefinitelyNonCyclic(String variable) {
        possiblyCyclicVariables.remove(new CyclicVariable(variable));
    }

    public boolean isPossiblyCyclic(String variable) {
        return possiblyCyclicVariables.contains(new CyclicVariable(variable));
    }

    public Set<CyclicVariable> getCyclicVariables() {
        return new HashSet<>(possiblyCyclicVariables);
    }

    public Set<CyclicVariable> getPossiblyCyclicVariables() {
        return possiblyCyclicVariables;
    }

    public void pushToStack(String var) {
        abstractStack.push(var);
    }

    public String popFromStack() {
        if (abstractStack.isEmpty()) {
            throw new IllegalStateException("Cannot pop from empty abstract stack");
        }
        return abstractStack.pop();
    }

    public String peekStack() {
        if (abstractStack.isEmpty()) {
            throw new IllegalStateException("Cannot peek empty abstract stack");
        }
        return abstractStack.peek();
    }

    public int getStackSize() {
        return abstractStack.size();
    }

    public List<String> getStackVariables() {
        return Collections.unmodifiableList(new ArrayList<>(abstractStack));
    }

    public boolean isStackEmpty() {
        return abstractStack.isEmpty();
    }

    public void reset() {
        possiblyCyclicVariables.clear();
        abstractStack.clear();
    }

    public CyclicityState deepCopy() {
        return new CyclicityState(this);
    }

    public CyclicityState union(CyclicityState other) {
        CyclicityState alignedOther = other.renameVariables(
                StackFrameMerge.rightToLeftStackRenaming(this.abstractStack, other.abstractStack));
        CyclicityState result = new CyclicityState();
        result.possiblyCyclicVariables.addAll(this.possiblyCyclicVariables);
        result.possiblyCyclicVariables.addAll(alignedOther.possiblyCyclicVariables);
        result.abstractStack.addAll(this.abstractStack);
        result.localTypes.putAll(this.localTypes);
        return result;
    }

    public String formatForLabel() {
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        boolean first = true;
        for (CyclicVariable cyclicVar : possiblyCyclicVariables) {
            if (!first) {
                sb.append(",");
            }
            sb.append(cyclicVar.getVariableName());
            first = false;
        }
        sb.append("}");
        return sb.toString();
    }

    @Override
    public String toString() {
        return "CyclicityState{" +
                "possiblyCyclic=" + formatForLabel() +
                ", stack=" + abstractStack +
                '}';
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj)
            return true;
        if (obj == null || getClass() != obj.getClass())
            return false;

        CyclicityState other = (CyclicityState) obj;
        return possiblyCyclicVariables.equals(other.possiblyCyclicVariables) &&
                abstractStack.equals(other.abstractStack);
    }

    @Override
    public int hashCode() {
        return possiblyCyclicVariables.hashCode() * 31 + abstractStack.hashCode();
    }

    private CyclicityState renameVariables(Map<String, String> renaming) {
        if (renaming.isEmpty()) {
            return deepCopy();
        }
        CyclicityState renamed = new CyclicityState();
        for (CyclicVariable variable : possiblyCyclicVariables) {
            String name = variable.getVariableName();
            renamed.possiblyCyclicVariables.add(new CyclicVariable(renaming.getOrDefault(name, name)));
        }
        for (String stackVar : abstractStack) {
            renamed.abstractStack.add(renaming.getOrDefault(stackVar, stackVar));
        }
        renamed.localTypes.putAll(this.localTypes);
        return renamed;
    }
}
