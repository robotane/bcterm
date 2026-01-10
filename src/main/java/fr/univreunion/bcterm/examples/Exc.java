package fr.univreunion.bcterm.examples;

/**
 * Example 5 of Spoto-Mesnard-Payet TOPLAS 2010 (Figure 3): an integer loop whose
 * body contains a {@code try/catch}. A {@code putfield} inside the {@code try}
 * might throw a {@code NullPointerException}; the handler catches it and
 * re-enters the loop <em>without</em> advancing the counter ({@code i += 2}).
 *
 * <p>Article result: {@code main_exc} TERMINATES, but proving it requires a
 * null-pointer analysis to discover that the {@code putfield} receiver
 * ({@code e = new Exc()}) is never null, so the {@code catch} edge can be pruned.
 * <em>Without</em> that pruning there is an apparent infinite loop through the
 * handler (the counter never advances on the exceptional path) and termination is
 * soundly reported UNKNOWN — exactly the situation the article describes.
 */
public class Exc {

    int f;

    public static void main_exc(String[] args) {
        Exc e = new Exc();
        int i = 0;
        while (i < 20) {
            try {
                if (i < 10) {
                    e.f = 5;            // putfield — may throw NPE (here: never, e != null)
                }
            } catch (NullPointerException ex) {
                continue;               // re-enter the loop WITHOUT executing i += 2
            }
            i += 2;
        }
    }

    /**
     * Variable-bound variant that shows the exception + null-pointer pruning chain
     * end to end, and TERMINATES. The {@code catch} re-enters the loop without
     * advancing the counter, so without pruning it is an apparent infinite loop
     * (UNKNOWN). The {@code putfield} receiver {@code e = new Exc()} is non-null, so
     * the null-pointer analysis prunes the {@code catch} edge; the body is then the
     * plain up-counter {@code for (i = 0; i < n; i++)} whose ranking function
     * {@code n - i} cTI synthesises — TERMINATES.
     *
     * <p>(No inner {@code if}, unlike {@code main_exc}: that would split the body
     * into a diamond whose join block blocks loop inlining, leaving a multi-predicate
     * 2-variable cycle that needs a ranking engine — a backend-precision matter
     * unrelated to exceptions. {@code main_exc} itself, an increasing counter with a
     * constant bound, is ranked by the in-house prover — also unrelated to exceptions.)
     */
    public static void main_exc_var(int n) {
        Exc e = new Exc();
        int i = n;
        while (i > 0) {
            try {
                e.f = 5;
            } catch (NullPointerException ex) {
                continue;               // re-enter the loop WITHOUT executing i--
            }
            i--;
        }
    }

    /**
     * Soundness guard for null-pointer pruning. Here the {@code putfield} receiver
     * {@code e} is a <em>parameter</em>, so it may be null and the {@code catch} edge
     * must NOT be pruned. The handler re-enters the loop without decrementing
     * {@code i}, so the apparent infinite loop remains and termination must stay
     * UNKNOWN. (Same loop as {@code main_exc_var}, which TERMINATES once {@code e} is
     * the non-null result of {@code new}.) Guards against over-pruning, which would
     * be unsound.
     */
    public static void main_exc_param(Exc e, int n) {
        int i = n;
        while (i > 0) {
            try {
                e.f = 5;                // e is a parameter — possibly null
            } catch (NullPointerException ex) {
                continue;
            }
            i--;
        }
    }

    /**
     * Soundness guard for {@code athrow}. An explicit {@code throw} <em>always</em>
     * raises an exception, so its {@code catch} edge must never be pruned (unlike a
     * field access, whose receiver may be non-null). The handler re-enters the loop
     * without decrementing {@code i}, so termination must stay UNKNOWN. The block
     * containing the {@code throw} has the handler as its only successor (no normal
     * continuation), which is exactly how the pruning recognises an always-throwing
     * block and leaves its edge intact.
     */
    public static void main_rethrow(RuntimeException given, int n) {
        int i = n;
        while (i > 0) {
            try {
                throw given;            // athrow — always throws
            } catch (RuntimeException ex) {
                continue;               // re-enter the loop WITHOUT decrementing i
            }
        }
    }

    /**
     * Soundness guard for {@code idiv} (audit S4). An integer division may raise
     * {@code ArithmeticException} (/ by zero), so its {@code catch} edge must be
     * built — the handler here re-enters the loop without decrementing {@code i},
     * an apparent infinite loop, so termination must stay UNKNOWN. If {@code idiv}
     * is absent from {@code canThrow}, no exceptional edge is created, the handler
     * is pruned as unreachable, the body collapses to the plain down-counter
     * {@code i--}, and the loop is wrongly proved terminating — structurally the
     * {@code Init.n} pruning bug under a division.
     */
    public static void main_arith_catch(int n) {
        int i = n;
        while (i > 0) {
            try {
                int x = n / (i - i);    // idiv — may throw ArithmeticException
                x++;
            } catch (ArithmeticException ex) {
                continue;               // re-enter the loop WITHOUT decrementing i
            }
            i--;
        }
    }

    /**
     * Type-aware exceptional-edge pruning (TOPLAS 2010 §5 {@code top_is_instance_of}).
     * Byte-for-byte the loop of {@code main_exc_param} — a {@code putfield} on a
     * <em>parameter</em> receiver (possibly null, so the null analysis does NOT prune
     * its NPE edge) and a handler that re-enters the loop without decrementing — EXCEPT
     * the catch type is {@code ArithmeticException}, which can never catch the
     * {@code putfield}'s {@code NullPointerException}. The handler is therefore
     * unreachable from this instruction: a real NPE propagates out of the method, it
     * does not re-enter the loop. Type-pruning removes the spurious edge, leaving the
     * plain down-counter — TERMINATES. The contrast with {@code main_exc_param}
     * (catch {@code NullPointerException} → edge kept → UNKNOWN) is exactly the
     * precision the typed dispatch buys, and the matched-type case is the soundness
     * guard that it is not over-pruning.
     */
    public static void main_typed_catch_mismatch(Exc e, int n) {
        int i = n;
        while (i > 0) {
            try {
                e.f = 5;                // putfield on a parameter — NPE only, edge kept by null analysis
            } catch (ArithmeticException ex) {   // cannot catch NPE → edge is spurious
                continue;
            }
            i--;
        }
    }
}
