package fr.univreunion.bcterm.solver;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Produces the article-style termination report of
 * Spoto-Mesnard-Payet TOPLAS 2010, §2 (p.5):
 *
 * <pre>
 * All calls to these methods terminate:
 *   &lt;signature&gt;
 * Some calls to these methods might not terminate:
 *   &lt;signature&gt;   [introduces|inherits]
 * </pre>
 *
 * <p>A method is split into one of three buckets (paper §2):
 * <ul>
 *   <li><b>terminate</b> — every reachable call to it provably terminates;</li>
 *   <li><b>introduces</b> non-termination — it might diverge because of a loop
 *       inside its <em>own</em> code (one of its block predicates lies on a
 *       cycle of the CLP call graph not proved terminating);</li>
 *   <li><b>inherits</b> non-termination — it might diverge only because it calls
 *       (transitively) a method that introduces non-termination.</li>
 * </ul>
 *
 * <p>The classification is <em>context sensitive</em> and computed by
 * reachability from a chosen entry method's CLP predicate, so the same method
 * (e.g. {@code expand}) is reported as terminating when the entry only calls it
 * on acyclic data and as introducing non-termination when the entry builds a
 * cycle first — exactly as in the paper's Figure-1 examples.
 */
public final class TerminationReporter {

    private TerminationReporter() {}

    private static final java.util.logging.Logger logger =
            fr.univreunion.bcterm.util.Logger.getLogger(TerminationReporter.class);

    /** Per-method verdict bucket. */
    public enum Kind { TERMINATES, INTRODUCES, INHERITS }

    private static final Pattern ATOM = Pattern.compile("([a-z_][A-Za-z0-9_]*)\\s*\\(");

    /**
     * Builds the report for calls reachable from {@code entryMethod}.
     *
     * @param program      the analysed program
     * @param plFile       the CLP(PL) file already exported for {@code program}
     * @param prover       prover used to obtain per-predicate verdicts
     * @param entryMethod  name of the entry method (e.g. {@code "main"})
     */
    public static String report(Program program, File plFile,
            BinTermProver prover, String entryMethod) {
        Map<String, TerminationResult> verdict = prover.proveAll(plFile);
        if (verdict.isEmpty()) {
            return "[report] cTI unavailable — no verdicts computed.\n";
        }
        String clp = readOrEmpty(plFile);
        Map<String, Set<String>> graph = callGraph(clp);

        // predicate functor -> owning method (longest sanitized-name match)
        Map<String, Method> owner = predicateOwners(program, graph.keySet());

        // Reachable predicates from the entry method's default predicate.
        // entryMethod is already a functor base (Method.functorBase()).
        Set<String> reachable = reachableFrom("m_" + entryMethod, graph);

        // Predicates that lie on a cycle of the call graph (own-loop detection).
        Set<String> onCycle = predicatesOnCycle(graph, reachable);

        // Gather, per method, its reachable entry predicates and block predicates.
        Map<Method, List<String>> entryPreds = new LinkedHashMap<Method, List<String>>();
        Map<Method, List<String>> blockPreds = new LinkedHashMap<Method, List<String>>();
        for (String pred : reachable) {
            Method m = owner.get(pred);
            if (m == null) continue;
            if (pred.startsWith("m_")) addTo(entryPreds, m, pred);
            else if (pred.startsWith("b_")) addTo(blockPreds, m, pred);
        }

        // Classify each involved method.
        Map<Method, Kind> kinds = new LinkedHashMap<Method, Kind>();
        Set<Method> involved = new LinkedHashSet<Method>();
        involved.addAll(entryPreds.keySet());
        involved.addAll(blockPreds.keySet());
        for (Method m : involved) {
            // A method introduces non-termination if one of its OWN block predicates
            // lies on a call-graph cycle and is unprovable. Under the faithful Def 53
            // clause-(5) encoding the complete call carries NO m_callee atom, so a
            // callee's method-entry predicate m_<callee> is no longer reachable from
            // its caller — only the callee's block predicates are (via the divergent
            // clause (6)). Hence own-loop detection must drive the verdict directly,
            // not merely refine an entry-predicate "might diverge" that the composed
            // encoding can leave unreachable.
            boolean ownLoop = false;
            for (String b : orEmpty(blockPreds.get(m))) {
                if (onCycle.contains(b) && verdict.get(b) == TerminationResult.UNKNOWN) {
                    ownLoop = true;
                    break;
                }
            }
            boolean mightDiverge = ownLoop || anyUnknown(entryPreds.get(m), verdict);
            if (!mightDiverge) {
                kinds.put(m, Kind.TERMINATES);
                continue;
            }
            kinds.put(m, ownLoop ? Kind.INTRODUCES : Kind.INHERITS);
        }
        return format(program, kinds);
    }

    // =========================================================================
    // Report formatting (paper §2 layout)
    // =========================================================================

    private static String format(Program program, Map<Method, Kind> kinds) {
        List<Method> terminate = new ArrayList<Method>();
        List<Method> diverge = new ArrayList<Method>();
        for (Map.Entry<Method, Kind> e : kinds.entrySet()) {
            (e.getValue() == Kind.TERMINATES ? terminate : diverge).add(e.getKey());
        }
        StringBuilder sb = new StringBuilder();
        sb.append("All calls to these methods terminate:\n");
        for (Method m : terminate) sb.append("  ").append(signature(program, m)).append('\n');
        if (!diverge.isEmpty()) {
            sb.append("Some calls to these methods might not terminate:\n");
            int width = 0;
            for (Method m : diverge) width = Math.max(width, signature(program, m).length());
            for (Method m : diverge) {
                String sig = signature(program, m);
                sb.append("  ").append(sig);
                for (int i = sig.length(); i < width + 2; i++) sb.append(' ');
                sb.append(kinds.get(m) == Kind.INTRODUCES ? "[introduces]" : "[inherits]").append('\n');
            }
        }
        return sb.toString();
    }

    /** Java-source-like signature, e.g. {@code public static C.main(String[]):void}. */
    static String signature(Program program, Method m) {
        StringBuilder sb = new StringBuilder();
        String vis = m.visibility();
        if (!vis.isEmpty()) sb.append(vis).append(' ');
        if (m.isStatic()) sb.append("static ");
        sb.append(program.getName()).append('.').append(m.getName());
        String sig = m.getSignature() == null ? "()" : m.getSignature();
        // Constructors / class initialisers carry no return type in the report.
        if (("<init>".equals(m.getName()) || "<clinit>".equals(m.getName()))) {
            int colon = sig.lastIndexOf(':');
            if (colon >= 0) sig = sig.substring(0, colon);
        }
        sb.append(sig);
        return sb.toString();
    }

    // =========================================================================
    // CLP call-graph extraction
    // =========================================================================

    /** Parses the CLP text into a map: head functor -> set of body predicate functors. */
    static Map<String, Set<String>> callGraph(String clp) {
        Map<String, Set<String>> graph = new LinkedHashMap<String, Set<String>>();
        for (String clause : splitClauses(clp)) {
            int arrow = clause.indexOf(":-");
            String headPart = arrow < 0 ? clause : clause.substring(0, arrow);
            String bodyPart = arrow < 0 ? "" : clause.substring(arrow + 2);
            String head = firstFunctor(headPart);
            if (head == null) continue;
            Set<String> callees = graph.get(head);
            if (callees == null) { callees = new LinkedHashSet<String>(); graph.put(head, callees); }
            for (String f : bodyFunctors(bodyPart)) {
                if (!"cti".equals(f)) callees.add(f);
            }
        }
        return graph;
    }

    /** Splits the program text into clauses terminated by a line ending in '.'. */
    private static List<String> splitClauses(String clp) {
        List<String> clauses = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        for (String raw : clp.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("%")) continue;
            cur.append(' ').append(line);
            if (line.endsWith(".")) {
                clauses.add(cur.toString());
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) clauses.add(cur.toString());
        return clauses;
    }

    private static String firstFunctor(String s) {
        Matcher mt = ATOM.matcher(s);
        return mt.find() ? mt.group(1) : null;
    }

    /** Body predicate functors, skipping the contents of any {@code cti:{...}} block. */
    private static List<String> bodyFunctors(String body) {
        StringBuilder stripped = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') { if (depth > 0) depth--; }
            else if (depth == 0) stripped.append(c);
        }
        List<String> out = new ArrayList<String>();
        Matcher mt = ATOM.matcher(stripped);
        while (mt.find()) out.add(mt.group(1));
        return out;
    }

    // =========================================================================
    // Graph algorithms
    // =========================================================================

    private static Set<String> reachableFrom(String start, Map<String, Set<String>> graph) {
        Set<String> seen = new LinkedHashSet<String>();
        Deque<String> q = new ArrayDeque<String>();
        q.add(start); seen.add(start);
        while (!q.isEmpty()) {
            String p = q.poll();
            for (String s : orEmptySet(graph.get(p))) if (seen.add(s)) q.add(s);
        }
        return seen;
    }

    /** Predicates (restricted to {@code scope}) that can reach themselves. */
    private static Set<String> predicatesOnCycle(Map<String, Set<String>> graph, Set<String> scope) {
        Set<String> onCycle = new LinkedHashSet<String>();
        for (String p : scope) {
            if (reachesSelf(p, graph)) onCycle.add(p);
        }
        return onCycle;
    }

    private static boolean reachesSelf(String start, Map<String, Set<String>> graph) {
        Set<String> seen = new LinkedHashSet<String>();
        Deque<String> q = new ArrayDeque<String>(orEmptySet(graph.get(start)));
        while (!q.isEmpty()) {
            String p = q.poll();
            if (p.equals(start)) return true;
            if (seen.add(p)) q.addAll(orEmptySet(graph.get(p)));
        }
        return false;
    }

    // =========================================================================
    // Predicate -> method mapping
    // =========================================================================

    private static Map<String, Method> predicateOwners(Program program, Set<String> predicates) {
        // Longest sanitized-name match wins (disambiguates e.g. main vs main_term).
        List<Method> methods = new ArrayList<Method>(program.getMethods().values());
        Map<String, Method> owner = new LinkedHashMap<String, Method>();
        for (String pred : predicates) {
            Method best = null;
            int bestLen = -1;
            for (Method m : methods) {
                String s = m.functorBase();
                if (s.length() > bestLen && belongsTo(pred, s)) { best = m; bestLen = s.length(); }
            }
            if (best != null) owner.put(pred, best);
        }
        return owner;
    }

    private static boolean belongsTo(String pred, String sani) {
        return pred.equals("m_" + sani)
                || pred.startsWith("m_" + sani + "__")
                || pred.startsWith("b_" + sani + "_");
    }

    // =========================================================================
    // Small helpers
    // =========================================================================

    private static boolean anyUnknown(List<String> preds, Map<String, TerminationResult> verdict) {
        for (String p : orEmpty(preds)) if (verdict.get(p) == TerminationResult.UNKNOWN) return true;
        return false;
    }

    private static void addTo(Map<Method, List<String>> map, Method m, String v) {
        List<String> l = map.get(m);
        if (l == null) { l = new ArrayList<String>(); map.put(m, l); }
        l.add(v);
    }

    private static List<String> orEmpty(List<String> l) {
        return l == null ? Collections.<String>emptyList() : l;
    }

    private static Set<String> orEmptySet(Set<String> s) {
        return s == null ? Collections.<String>emptySet() : s;
    }

    private static String sanitize(String name) {
        return name.replaceAll("[^A-Za-z0-9_]", "_");
    }

    private static String readOrEmpty(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }
        catch (IOException e) {
            // The report degrades gracefully to an empty precondition suffix; still
            // surface the read failure so a silently missing file is diagnosable.
            logger.warning("Could not read report input " + f + " — " + e.getMessage());
            return "";
        }
    }
}
