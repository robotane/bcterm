package fr.univreunion.bcterm.solver;

import java.util.List;
import java.util.Map;

import fr.univreunion.rati.its.ItsTransition;
import fr.univreunion.rati.ranking.FarkasRanking;
import fr.univreunion.rati.ranking.NonTermination;

/**
 * Lifts RaTI's <em>ITS-level</em> non-termination witness to a SOUND
 * <em>program-level</em> non-termination proof, or refuses to.
 *
 * <p>The path-length front-end over-approximates the program (concrete runs ⊆ ITS
 * runs), so a non-terminating ITS does not by itself imply the program diverges —
 * the recurrent run may use tuples introduced by a lossy denotation (havoc, a free
 * primitive {@code getfield}, a division envelope, a call/{@code extend^PL}) with no
 * concrete witness. RaTI's {@link NonTermination.Witness} is checked here against
 * three clauses that together make the infinite ITS run a genuine concrete one:
 *
 * <ol>
 *   <li><b>Exact fragment</b> — every transition on the stem ({@code path}) and the
 *       recurrent {@code cycle} is {@link ItsTransition#isExact() EXACT} (its block
 *       relation is a tight {@code α ∘ (concrete step)}); the synthetic
 *       {@code koat_init} entry rule is exempt, its input freedom being the
 *       legitimate existential quantifier of non-termination.</li>
 *   <li><b>Bounded step</b> — every formal of the determinised cycle step is either
 *       held ({@code X' = X}) or driven to an integer constant ({@code X' = c}), so the
 *       state is fixed from the first iteration on: no value grows past the 32-bit
 *       {@code int} range on the infinite run, and the abstraction's ℤ arithmetic
 *       coincides with the wrapping concrete step. (A growing counter could wrap and
 *       revive a guard, making the ITS run spurious; a constant reset — the bytecode
 *       stack discipline resetting a temporary each turn — stays representable and is
 *       just as sound as identity. A non-constant, non-identity update is refused.)</li>
 *   <li><b>Realizable entry</b> — RaTI found a concrete reachable entry state
 *       (re-verified in {@link java.math.BigInteger}), so the stem is instantiable.</li>
 * </ol>
 *
 * <p>Then, from that concrete entry, exactness makes {@code α} commute with each step,
 * so the concrete trace follows the stem into the recurrent set and the stationary
 * cycle keeps it there forever: the program has an infinite run. Non-termination is
 * existential, so one such input suffices. Anything short of all three clauses returns
 * {@code false} (UNKNOWN) — the conservative direction, since a false NONTERMINATES on
 * a terminating program is the dual of a false TERMINATES.
 */
public final class NonTermRealizability {

    private NonTermRealizability() {}

    private static final String ENTRY = RatiItsBridge.INIT;   // "koat_init"

    /**
     * Whether {@code cert}'s ITS-level non-termination lifts to the program, using
     * {@code exact} (RaTI transition identity → EXACT, from {@link RatiItsBridge.Tagged}).
     */
    public static boolean certify(FarkasRanking.Certificate cert,
            Map<ItsTransition, Boolean> exact) {
        if (cert == null || cert.verdict != FarkasRanking.Verdict.NONTERMINATES) return false;
        NonTermination.Witness w = cert.nonTermination;
        if (w == null || w.cycle == null || w.cycle.isEmpty()) return false;
        // Clause 3: a concrete reachable entry (and head) state was found.
        if (w.entryState == null || w.headState == null) return false;
        // Clause 1: exact stem + cycle (koat_init entry rule exempt).
        if (!allExact(w.path, exact) || !allExact(w.cycle, exact)) return false;
        // Clause 2: the cycle step is bounded (identity or constant) on every formal.
        return isStationary(w.loopStep);
    }

    private static boolean allExact(List<ItsTransition> ts, Map<ItsTransition, Boolean> exact) {
        if (ts == null) return true;
        for (ItsTransition t : ts) {
            if (ENTRY.equals(t.source().name())) continue;   // input-freedom entry rule
            Boolean ex = exact.get(t);
            if (ex == null || !ex.booleanValue()) return false;
        }
        return true;
    }

    /**
     * Whether every determinised loop-step formal is <em>bounded</em>: each rendered
     * {@code "X' = rhs"} (see {@code NonTermination.renderStep}) has {@code rhs} either
     * the formal itself ({@code X}, identity) or an integer literal ({@code c}, a
     * constant reset). Both keep the value in a finite representable set, so no formal
     * grows and the state is fixed from the first turn on. Any other {@code rhs} (an
     * arithmetic update depending on a formal) fails. An empty step is trivially bounded.
     */
    static boolean isStationary(List<String> loopStep) {
        if (loopStep == null || loopStep.isEmpty()) return true;
        for (String s : loopStep) {
            int eq = s.indexOf(" = ");
            if (eq < 0) return false;
            String lhs = s.substring(0, eq).trim();          // "LI0'"
            String rhs = s.substring(eq + 3).trim();         // "LI0" or "0"
            if (!lhs.endsWith("'")) return false;
            String var = lhs.substring(0, lhs.length() - 1);
            if (rhs.equals(var)) continue;                   // identity: held
            if (!isIntegerLiteral(rhs)) return false;        // else must be a constant reset
        }
        return true;
    }

    /** An optionally-signed decimal integer literal ({@code "0"}, {@code "-1"}, {@code "42"}). */
    private static boolean isIntegerLiteral(String s) {
        int i = 0, n = s.length();
        if (n == 0) return false;
        if (s.charAt(0) == '-' || s.charAt(0) == '+') i = 1;
        if (i == n) return false;
        for (; i < n; i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        return true;
    }
}
