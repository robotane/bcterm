package fr.univreunion.bcterm.analysis.sharing;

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

/**
 * Represents the sharing state of variables during program analysis.
 * 
 * This class tracks sharing relationships between variables and maintains an
 * abstract stack.
 * It provides methods to add, query, and manipulate sharing pairs, as well as
 * perform
 * transitive closure computation on sharing relationships.
 */
public class SharingState implements StackFrameState {

    private final Set<SharingPair> sharingPairs;

    private final Stack<String> abstractStack;

    /** Declared type per local variable, populated at method entry for SV_τ filtering. */
    private final Map<String, String> localTypes;

    /**
     * Constructs a new SharingState with empty sharing pairs and an empty abstract
     * stack.
     * 
     * Initializes the internal data structures for tracking variable sharing
     * relationships
     * and maintaining an abstract representation of a stack during program
     * analysis.
     */
    public SharingState() {
        this.sharingPairs = new HashSet<>();
        this.abstractStack = new Stack<>();
        this.localTypes = new HashMap<>();
    }

    /**
     * Constructs a new SharingState by creating a deep copy of another
     * SharingState.
     *
     * Creates a new instance with a copy of the sharing pairs and a copy of the
     * abstract stack
     * from the provided SharingState instance.
     *
     * @param other The SharingState to copy from
     */
    public SharingState(SharingState other) {
        this.sharingPairs = new HashSet<>(other.sharingPairs);
        this.abstractStack = new Stack<>();
        this.abstractStack.addAll(other.abstractStack);
        this.localTypes = new HashMap<>(other.localTypes);
    }

    /**
     * Factory for a method entry state that records declared parameter types for SV_τ filtering.
     * Parses the signature "(Type1,Type2,...):ReturnType"; l0 is 'this' (always a reference).
     */
    public static SharingState forMethodEntry(String signature) {
        SharingState state = new SharingState();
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

    /** Associates a declared type with a local variable for SV_τ filtering. */
    public void setLocalType(String variable, String type) {
        localTypes.put(variable, type);
    }

    /** Returns the declared type of a local variable, or null if unknown. */
    public String getLocalType(String variable) {
        return localTypes.get(variable);
    }

    public void reset() {
        sharingPairs.clear();
        abstractStack.clear();
    }

    public void addSharingPair(String var1, String var2) {
        sharingPairs.add(new SharingPair(var1, var2));
    }

    public boolean hasSelfPair(String var) {
        return sharingPairs.contains(new SharingPair(var, var));
    }

    public boolean isStackEmpty() {
        return abstractStack.isEmpty();
    }

    public Set<SharingPair> getSharingPairs() {
        return new HashSet<>(sharingPairs);
    }

    public boolean mayShare(String var1, String var2) {
        if (var1.equals(var2)) {
            return true;
        }

        return sharingPairs.contains(new SharingPair(var1, var2)) ||
                sharingPairs.contains(new SharingPair(var2, var1));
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

    public Set<String> getSharingVarsWith(String var) {
        Set<String> sharingVars = new HashSet<>();

        for (SharingPair pair : sharingPairs) {
            if (pair.getVar1().equals(var)) {
                sharingVars.add(pair.getVar2());
            } else if (pair.getVar2().equals(var)) {
                sharingVars.add(pair.getVar1());
            }
        }

        return sharingVars;
    }

    public String formatForLabel() {
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        boolean first = true;
        for (SharingPair pair : sharingPairs) {
            if (!first) {
                sb.append(",");
            }
            sb.append(pair.toString());
            first = false;
        }
        sb.append("}");
        return sb.toString();
    }

    public SharingState copy() {
        SharingState copy = new SharingState();
        copy.sharingPairs.addAll(this.sharingPairs);
        copy.abstractStack.addAll(this.abstractStack);
        copy.localTypes.putAll(this.localTypes);
        return copy;
    }

    @Override
    public String toString() {
        return "SharingState{" +
                "sharingPairs=" + formatForLabel() +
                ", stack=" + abstractStack +
                '}';
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj)
            return true;
        if (obj == null || getClass() != obj.getClass())
            return false;

        SharingState other = (SharingState) obj;

        return sharingPairs.equals(other.sharingPairs) && abstractStack.equals(other.abstractStack);
    }

    @Override
    public int hashCode() {
        return sharingPairs.hashCode() * 31 + abstractStack.hashCode();
    }

    public void computeTransitiveClosure() {
        Set<SharingPair> newPairs = new HashSet<>();
        boolean changed;

        do {
            changed = false;

            for (SharingPair pair1 : sharingPairs) {
                for (SharingPair pair2 : sharingPairs) {
                    SharingPair newPair = null;

                    // Case 1: (a,b) and (b,c) -> (a,c)
                    if (pair1.getVar2().equals(pair2.getVar1())) {
                        newPair = new SharingPair(pair1.getVar1(), pair2.getVar2());
                    }

                    // Case 2: (a,b) and (c,b) -> (a,c)
                    else if (pair1.getVar2().equals(pair2.getVar2())) {
                        newPair = new SharingPair(pair1.getVar1(), pair2.getVar1());
                    }

                    // Case 3: (b,a) and (b,c) -> (a,c)
                    else if (pair1.getVar1().equals(pair2.getVar1())) {
                        newPair = new SharingPair(pair1.getVar2(), pair2.getVar2());
                    }

                    // Case 4: (b,a) and (c,b) -> (c,a)
                    else if (pair1.getVar1().equals(pair2.getVar2())) {
                        newPair = new SharingPair(pair1.getVar2(), pair2.getVar1());
                    }

                    if (newPair != null && !sharingPairs.contains(newPair)) {
                        newPairs.add(newPair);
                        changed = true;
                    }
                }
            }

            sharingPairs.addAll(newPairs);
            newPairs.clear();
        } while (changed);
    }

    public void removeSharingPairsFor(String var) {
        sharingPairs.removeIf(pair -> pair.getVar1().equals(var) || pair.getVar2().equals(var));
    }

    // Definition 27 (Secci-Spoto SAS 2005): sh^*_V — add (v1,v2) if both share with some element of V
    public void starClosureWrtV(Set<String> V) {
        Set<String> reachFromV = new HashSet<>();
        for (String v : V) {
            reachFromV.addAll(getSharingVarsWith(v));
            if (hasSelfPair(v)) reachFromV.add(v);
        }
        for (String v1 : reachFromV) {
            for (String v2 : reachFromV) {
                sharingPairs.add(new SharingPair(v1, v2));
            }
        }
    }

    public SharingState deepCopy() {
        SharingState copy = new SharingState();
        for (SharingPair pair : sharingPairs) {
            copy.sharingPairs.add(new SharingPair(pair.getVar1(), pair.getVar2()));
        }
        copy.abstractStack.addAll(this.abstractStack);
        copy.localTypes.putAll(this.localTypes);
        return copy;
    }

    public SharingState union(SharingState other) {
        SharingState alignedOther = other.renameVariables(
                StackFrameMerge.rightToLeftStackRenaming(this.abstractStack, other.abstractStack));
        SharingState result = new SharingState();

        result.sharingPairs.addAll(this.sharingPairs);
        result.sharingPairs.addAll(alignedOther.sharingPairs);
        result.abstractStack.addAll(this.abstractStack);
        result.localTypes.putAll(this.localTypes);

        result.computeTransitiveClosure();
        return result;
    }

    public SharingState intersection(SharingState other) {
        SharingState result = new SharingState();

        for (SharingPair pair : this.sharingPairs) {
            if (other.sharingPairs.contains(pair)) {
                result.sharingPairs.add(pair);
            }
        }

        for (String var : this.abstractStack) {
            if (other.abstractStack.contains(var)) {
                result.abstractStack.add(var);
            }
        }

        return result;
    }

    private SharingState renameVariables(Map<String, String> renaming) {
        if (renaming.isEmpty()) {
            return copy();
        }
        SharingState renamed = new SharingState();
        for (SharingPair pair : sharingPairs) {
            String left = renaming.getOrDefault(pair.getVar1(), pair.getVar1());
            String right = renaming.getOrDefault(pair.getVar2(), pair.getVar2());
            renamed.sharingPairs.add(new SharingPair(left, right));
        }
        for (String stackVar : abstractStack) {
            renamed.abstractStack.add(renaming.getOrDefault(stackVar, stackVar));
        }
        renamed.localTypes.putAll(this.localTypes);
        return renamed;
    }
}
