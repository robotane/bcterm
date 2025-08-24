package fr.univreunion.bcterm.analysis.aliasing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Abstract Constraint Graph (ACG).
 *
 * <p>Def 12 of Nikolić &amp; Spoto ICTAC 2012, p.80:
 * <blockquote>
 *   Let P be the program under analysis, already in the form of a CFG of
 *   basic blocks for each method or constructor.  The abstract constraint
 *   graph (ACG) for P is a directed graph ⟨V, E⟩ where:
 *   <ul>
 *     <li>V contains a node [ins] for each bytecode ins in P;</li>
 *     <li>V contains nodes [exit@m] and [exception@m] for each method m;</li>
 *     <li>each node contains an abstract element A approximating aliasing;</li>
 *     <li>E contains 1-1 or 2-1 arcs, each with a propagation rule.</li>
 *   </ul>
 * </blockquote>
 *
 * <p>Solving the ACG via chaotic iteration (Def 13) yields the aliasing
 * solution at each node.  That computation is performed by
 * {@link AliasingAnalysis}.
 */
public final class ACG {

    private final Set<ACGNode> nodes = new LinkedHashSet<ACGNode>();
    private final List<ACGArc> arcs = new ArrayList<ACGArc>();

    /** Incoming arcs per destination node — used by the worklist driver. */
    private final Map<ACGNode, List<ACGArc>> incomingArcs =
            new LinkedHashMap<ACGNode, List<ACGArc>>();

    /** Outgoing arcs per source node — used to propagate changes. */
    private final Map<ACGNode, List<ACGArc>> outgoingArcs =
            new LinkedHashMap<ACGNode, List<ACGArc>>();

    public void addNode(ACGNode node) {
        nodes.add(node);
        incomingArcs.putIfAbsent(node, new ArrayList<ACGArc>());
        outgoingArcs.putIfAbsent(node, new ArrayList<ACGArc>());
    }

    public void addArc(ACGArc arc) {
        arcs.add(arc);
        for (ACGNode src : arc.getSources()) {
            outgoingArcs.computeIfAbsent(src, k -> new ArrayList<ACGArc>()).add(arc);
        }
        incomingArcs.computeIfAbsent(arc.getDestination(), k -> new ArrayList<ACGArc>()).add(arc);
    }

    public Set<ACGNode> getNodes() {
        return Collections.unmodifiableSet(nodes);
    }

    public List<ACGArc> getArcs() {
        return Collections.unmodifiableList(arcs);
    }

    public List<ACGArc> getIncomingArcs(ACGNode node) {
        List<ACGArc> in = incomingArcs.get(node);
        return in != null ? Collections.unmodifiableList(in) : Collections.<ACGArc>emptyList();
    }

    public List<ACGArc> getOutgoingArcs(ACGNode node) {
        List<ACGArc> out = outgoingArcs.get(node);
        return out != null ? Collections.unmodifiableList(out) : Collections.<ACGArc>emptyList();
    }
}
