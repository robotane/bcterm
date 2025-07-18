package fr.univreunion.bcterm.analysis.pathlength;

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
 * Abstract state for the path-length analysis using a Difference-Bound Matrix (DBM).
 *
 * Each entry D[x][y] = c encodes PL(x) - PL(y) ≤ c.
 * The special variable ZERO represents the constant 0, so D[x][ZERO] = c means PL(x) ≤ c.
 *
 * Variables absent from the map have no upper bound (treated as ω).
 * The domain is closed under Floyd-Warshall after every mutation.
 */
public class PathLengthState implements StackFrameState {

    static final String ZERO = "ZERO";
    // INF = no constraint (ω). Use MAX_VALUE/4 to avoid overflow in additions.
    private static final int INF = Integer.MAX_VALUE / 4;

    private final Map<String, Map<String, Integer>> bounds;
    private final Stack<String> abstractStack;

    public PathLengthState() {
        this.bounds = new HashMap<>();
        this.abstractStack = new Stack<>();
    }

    private PathLengthState(Map<String, Map<String, Integer>> bounds, Stack<String> stack) {
        this.bounds = bounds;
        this.abstractStack = stack;
    }

    // ---- Low-level DBM access ----------------------------------------

    int get(String x, String y) {
        if (x.equals(y)) return 0;
        Map<String, Integer> row = bounds.get(x);
        if (row == null) return INF;
        return row.getOrDefault(y, INF);
    }

    void put(String x, String y, int c) {
        if (x.equals(y)) return;
        if (c >= INF) {
            // No constraint — remove entry
            Map<String, Integer> row = bounds.get(x);
            if (row != null) row.remove(y);
            return;
        }
        bounds.computeIfAbsent(x, k -> new HashMap<>()).put(y, c);
    }

    private void tightenRaw(String x, String y, int c) {
        int current = get(x, y);
        if (c < current) put(x, y, c);
    }

    /**
     * Rename oldVar to newVar in the DBM (copies all constraints, removes old entries).
     * Used to avoid name collisions when a result slot reuses the same name as its source.
     */
    void rename(String oldVar, String newVar) {
        Set<String> vars = new HashSet<>(getAllVariables());
        for (String v : vars) {
            if (v.equals(oldVar)) continue;
            int c = get(oldVar, v);
            if (c < INF) put(newVar, v, c);
            c = get(v, oldVar);
            if (c < INF) put(v, newVar, c);
        }
        bounds.remove(oldVar);
        for (Map<String, Integer> row : bounds.values()) {
            row.remove(oldVar);
        }
    }

    /** All variables currently mentioned in the DBM (including ZERO if present). */
    Set<String> getAllVariables() {
        Set<String> vars = new HashSet<>();
        for (Map.Entry<String, Map<String, Integer>> row : bounds.entrySet()) {
            vars.add(row.getKey());
            vars.addAll(row.getValue().keySet());
        }
        vars.add(ZERO);
        return vars;
    }

    // ---- High-level operations ---------------------------------------

    /** Add constraint PL(x) ≤ PL(y) + c (tighten D[x][y]) then close. */
    public void addUpperBoundRelative(String x, String y, int c) {
        tightenRaw(x, y, c);
        closure();
    }

    /** Set PL(x) = c exactly: project out x, then D[x][ZERO]=c, D[ZERO][x]=-c, close. */
    public void assignConst(String x, int c) {
        projectOut(x);
        put(x, ZERO, c);
        put(ZERO, x, -c);
        closure();
    }

    /** Set PL(x) = PL(y) + c exactly: project out x, then D[x][y]=c, D[y][x]=-c, close. */
    public void assign(String x, String y, int c) {
        if (x.equals(y)) return;
        projectOut(x);
        put(x, y, c);
        put(y, x, -c);
        closure();
    }

    /**
     * Remove variable x from the DBM: propagate constraints through x for all
     * remaining pairs, then delete all entries involving x.
     */
    public void projectOut(String x) {
        Set<String> vars = getAllVariables();
        vars.remove(x);
        for (String i : vars) {
            for (String j : vars) {
                int through = safeAdd(get(i, x), get(x, j));
                tightenRaw(i, j, through);
            }
        }
        // Remove all rows and columns for x
        bounds.remove(x);
        for (Map<String, Integer> row : bounds.values()) {
            row.remove(x);
        }
    }

    /** Floyd-Warshall transitive closure. */
    void closure() {
        Set<String> vars = getAllVariables();
        for (String k : vars) {
            for (String i : vars) {
                for (String j : vars) {
                    int through = safeAdd(get(i, k), get(k, j));
                    tightenRaw(i, j, through);
                }
            }
        }
    }

    private static int safeAdd(int a, int b) {
        if (a >= INF || b >= INF) return INF;
        long sum = (long) a + b;
        if (sum >= INF) return INF;
        return (int) sum;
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

    public List<String> getStackVariables() {
        return Collections.unmodifiableList(new ArrayList<>(abstractStack));
    }

    public boolean isStackEmpty() {
        return abstractStack.isEmpty();
    }

    // ---- Path-length queries ------------------------------------------

    /** Upper bound on PL(x), or OMEGA if unconstrained. */
    public PathLengthValue getPathLength(String x) {
        int ub = get(x, ZERO);
        if (ub >= INF) return PathLengthValue.OMEGA;
        return new PathLengthValue(ub);
    }

    /** Backward-compatible: per-variable upper bounds as PathLengthValue map. */
    public Map<String, PathLengthValue> getPathLengths() {
        Map<String, PathLengthValue> result = new HashMap<>();
        Set<String> vars = getAllVariables();
        vars.remove(ZERO);
        for (String v : vars) {
            int ub = get(v, ZERO);
            if (ub < INF) {
                result.put(v, new PathLengthValue(ub));
            }
        }
        return result;
    }

    // ---- Lattice operations -------------------------------------------

    public PathLengthState copy() {
        Map<String, Map<String, Integer>> newBounds = new HashMap<>();
        for (Map.Entry<String, Map<String, Integer>> entry : bounds.entrySet()) {
            newBounds.put(entry.getKey(), new HashMap<>(entry.getValue()));
        }
        Stack<String> newStack = new Stack<>();
        newStack.addAll(abstractStack);
        return new PathLengthState(newBounds, newStack);
    }

    public void reset() {
        bounds.clear();
        abstractStack.clear();
    }

    /**
     * LUB = component-wise max over all DBM entries (weaker = larger value).
     * Stack entries are merged positionally, with the right state renamed to the
     * left state's stack slots before joining constraints.
     */
    public PathLengthState union(PathLengthState other) {
        PathLengthState alignedOther = other.copy();
        Map<String, String> stackRenaming =
                StackFrameMerge.rightToLeftStackRenaming(this.abstractStack, other.abstractStack);
        for (Map.Entry<String, String> entry : stackRenaming.entrySet()) {
            alignedOther.rename(entry.getKey(), entry.getValue());
        }

        PathLengthState result = new PathLengthState();

        Set<String> allVars = new HashSet<>(this.getAllVariables());
        allVars.addAll(alignedOther.getAllVariables());

        for (String x : allVars) {
            for (String y : allVars) {
                if (x.equals(y)) continue;
                int a = this.get(x, y);
                int b = alignedOther.get(x, y);
                int lub = Math.max(a, b); // max = weaker upper bound = LUB
                result.put(x, y, lub);
            }
        }

        result.abstractStack.addAll(this.abstractStack);

        return result;
    }

    /**
     * For each finite constraint D[x][y] ≤ c in source, substitute x and y via
     * varMapping (ZERO always maps to itself), then tighten the corresponding entry
     * in this DBM. Closes once after all substitutions.
     */
    void instantiateFrom(PathLengthState source, Map<String, String> varMapping) {
        Set<String> srcVars = source.getAllVariables();
        boolean changed = false;
        for (String sx : srcVars) {
            String cx = sx.equals(ZERO) ? ZERO : varMapping.get(sx);
            if (cx == null) continue;
            for (String sy : srcVars) {
                if (sx.equals(sy)) continue;
                int c = source.get(sx, sy);
                if (c >= INF) continue;
                String cy = sy.equals(ZERO) ? ZERO : varMapping.get(sy);
                if (cy == null) continue;
                tightenRaw(cx, cy, c);
                changed = true;
            }
        }
        if (changed) closure();
    }

    // ---- Formatting ---------------------------------------------------

    public String formatForLabel() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        Set<String> vars = getAllVariables();
        vars.remove(ZERO);
        // Show upper bounds D[x][ZERO] = c  as  x≤c
        for (String v : vars) {
            int ub = get(v, ZERO);
            if (ub < INF) {
                if (!first) sb.append(", ");
                sb.append(v).append("≤").append(ub);
                first = false;
            }
        }
        // Show relational constraints D[x][y] = c (x≠ZERO, y≠ZERO) as  x-y≤c
        for (String x : vars) {
            for (String y : vars) {
                if (x.equals(y)) continue;
                int c = get(x, y);
                if (c < INF) {
                    if (!first) sb.append(", ");
                    sb.append(x).append("-").append(y).append("≤").append(c);
                    first = false;
                }
            }
        }
        return sb.append("}").toString();
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof PathLengthState)) return false;
        PathLengthState other = (PathLengthState) obj;
        // Compare normalized bounds (empty rows don't matter)
        if (!abstractStack.equals(other.abstractStack)) return false;
        Set<String> allVars = new HashSet<>(this.getAllVariables());
        allVars.addAll(other.getAllVariables());
        for (String x : allVars) {
            for (String y : allVars) {
                if (x.equals(y)) continue;
                if (this.get(x, y) != other.get(x, y)) return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        return bounds.hashCode() * 31 + abstractStack.hashCode();
    }

    @Override
    public String toString() {
        return "PathLengthState{" + formatForLabel() + ", stack=" + abstractStack + "}";
    }
}
