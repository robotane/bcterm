package fr.univreunion.bcterm.analysis.aliasing;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Chaotic-iteration solver for an {@link ACG}.
 *
 * <p>Def 13 of Nikolić &amp; Spoto ICTAC 2012, p.81:
 * <blockquote>
 *   The aliasing solution is the least element (w.r.t. ⊑) of the set of
 *   solutions of the constraint system defined by the ACG.  It is computed
 *   by chaotic iteration: start from the bottom of ⊑ (all expressions
 *   aliased everywhere), fire every arc once, and repeat until no node
 *   changes.
 * </blockquote>
 *
 * <p>Strategy: we treat {@code null} node state as ⊑-bottom (universe set)
 * without materialising the full 𝔼_τ universe.  When all sources of an arc
 * have non-null states we propagate; the result is meet-merged (⊔ = ∩) into
 * the destination.  If the destination changes, all arcs leaving that node
 * are re-added to the worklist.
 *
 * <p>Unlike the other three analyses, this pipeline is constraint-based
 * rather than denotational — the {@code denotational} skeleton is therefore
 * not instantiated here.
 */
public final class AliasingAnalysis {

    private AliasingAnalysis() {}

    /**
     * Solves the given ACG by chaotic iteration and returns it with all
     * node states set to their fixpoint values.
     *
     * <p>Nodes whose state is still {@code null} after convergence were never
     * reached (dead code).
     *
     * @param acg the ACG to solve (node states are mutated in-place)
     */
    public static void solve(ACG acg) {
        Deque<ACGArc> worklist = new ArrayDeque<ACGArc>(acg.getArcs());

        while (!worklist.isEmpty()) {
            ACGArc arc = worklist.poll();

            // Skip if any source has no state yet (null = ⊑-bottom; propagation
            // of bottom is the universe, but we cannot materialise it — skip and
            // wait until all sources are initialised by other arcs).
            List<AliasingState> sourceStates = new ArrayList<AliasingState>(arc.getSources().size());
            boolean allReady = true;
            for (ACGNode src : arc.getSources()) {
                AliasingState s = src.getState();
                if (s == null) { allReady = false; break; }
                sourceStates.add(s);
            }
            if (!allReady) continue;

            AliasingState propagated = arc.propagate(sourceStates);
            ACGNode dst = arc.getDestination();

            // Merge into destination: join (⊔ = ∩) with current state
            AliasingState merged;
            if (dst.getState() == null) {
                merged = propagated;
            } else {
                merged = dst.getState().lub(propagated);
            }

            if (dst.setState(merged)) {
                // Destination changed: re-fire all outgoing arcs
                worklist.addAll(acg.getOutgoingArcs(dst));
            }
        }
    }
}
