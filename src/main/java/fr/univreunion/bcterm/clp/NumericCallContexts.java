package fr.univreunion.bcterm.clp;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTargetResolver;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Closed-world <em>numeric</em> precondition per method (Plan A): the path-length values its
 * input locals are guaranteed to hold on every actual entry, given that — in a whole-program
 * analysis — the method is entered only from its in-program call sites.
 *
 * <p>The numeric sibling of {@link ClpPlExporter#guaranteedInputContexts}, which establishes
 * the <em>structural</em> guarantee (non-cyclic / disjoint inputs). Where the structural meet
 * intersects facts every site proves (acyclicity is monotone — a fact either holds or not),
 * the numeric guarantee is a <b>convex hull (JOIN)</b> of the per-site input polyhedra: an
 * actual entry's input vector comes from <em>some</em> call site, so it lies in that site's
 * polyhedron and hence in the join of them all. Proving termination under this join is an
 * unconditional proof of the method's termination <em>as the program runs it</em> (reported
 * closed-world, never as an open-world guarantee).
 *
 * <p>Sound conservative handling, mirroring the structural pass: an <em>unanalysable</em>
 * caller (unsupported body, or one whose forward fixpoint throws) could pass any value, so
 * every method it may reach is tainted and dropped — never discharged. A caller whose whole
 * body cannot even be enumerated blinds the guarantee globally (empty result). A callee with
 * no recorded site, or whose join is {@code ⊤} (no constraint), carries no precondition.
 *
 * <p>This is an opt-in reporting aid: it runs only on the {@code -Dbcterm.report} complexity
 * path, never on the default verdict/export path, so it adds no work to ordinary analysis.
 */
public final class NumericCallContexts {

    private NumericCallContexts() {}

    /**
     * Computes the closed-world numeric precondition for every method reachable from an
     * analysable call site.
     *
     * @param table the converged {@link ReturnSummaries} callee-summary table (reused, not recomputed)
     * @return method → precondition {@code PL_{argc,0→0,0}} over its input locals; methods with
     *         no non-trivial guarantee are absent
     */
    public static Map<Method, PLPolyhedron> compute(Program program,
            Map<Method, Integer> initLocals, CyclicityEffects.Summary cycEffects,
            CallTargetResolver resolver, Map<String, PLPolyhedron> table) {

        Map<Method, PLPolyhedron> hull = new LinkedHashMap<Method, PLPolyhedron>();
        Set<Method> tainted = new LinkedHashSet<Method>();

        for (Method caller : program.getMethods().values()) {
            Integer locals = initLocals.get(caller);
            if (caller.isUnsupported() || locals == null) {
                Set<Method> callees = ClpPlExporter.resolvedCallees(program, caller);
                if (callees == null) { disposeAll(hull); return Collections.emptyMap(); }
                tainted.addAll(callees);
                continue;
            }
            Map<Method, PLPolyhedron> sitePre;
            try {
                sitePre = ReturnSummaries.captureCallSitePreconditions(
                        program, caller, locals.intValue(), table, cycEffects, resolver);
            } catch (RuntimeException ex) {
                sitePre = null;
            }
            if (sitePre == null) {   // unanalysable caller: taint everything it may reach
                Set<Method> callees = ClpPlExporter.resolvedCallees(program, caller);
                if (callees == null) { disposeAll(hull); return Collections.emptyMap(); }
                tainted.addAll(callees);
                continue;
            }
            for (Map.Entry<Method, PLPolyhedron> e : sitePre.entrySet()) {
                PLPolyhedron prev = hull.get(e.getKey());
                if (prev == null) { hull.put(e.getKey(), e.getValue()); continue; }
                PLPolyhedron joined = prev.join(e.getValue());
                hull.put(e.getKey(), joined);
                prev.dispose();
                e.getValue().dispose();
            }
        }

        // Drop tainted callees (an unanalysable caller may enter them with anything) and
        // trivial hulls (⊤ — no constraint to inject).
        Map<Method, PLPolyhedron> out = new LinkedHashMap<Method, PLPolyhedron>();
        for (Map.Entry<Method, PLPolyhedron> e : hull.entrySet()) {
            if (tainted.contains(e.getKey()) || e.getValue().isTop() || e.getValue().isBottom()) {
                e.getValue().dispose();
                continue;
            }
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private static void disposeAll(Map<Method, PLPolyhedron> m) {
        for (PLPolyhedron p : m.values()) p.dispose();
        m.clear();
    }
}
