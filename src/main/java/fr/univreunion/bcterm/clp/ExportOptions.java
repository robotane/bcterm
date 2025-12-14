package fr.univreunion.bcterm.clp;

import java.util.Collections;
import java.util.Set;

/**
 * Per-export options for the CLP(PL) exporter — the explicit replacement for the
 * formerly {@code public static} mutable fields on {@link PolyClpRelationBuilder}
 * ({@code droppableCallees} / {@code dropCandidates}) that {@link
 * fr.univreunion.bcterm.Main}'s two-pass mutated by hand. Passing them as an
 * argument removes a global, thread-unsafe channel that could leak between tests.
 *
 * <p>The divergent-clause DROP (Def 53 clause 6 omission for a universally
 * terminating callee — the sound cTI analogue of BinTerm's per-SCC ranking) is
 * driven by two pieces of per-export state:
 * <ul>
 *   <li>{@link #droppableCallees} — input: {@code functorBase()}s whose clause (6)
 *       may be dropped (proved universally terminating by a prior pass). Empty ⇒
 *       no drop (strict Def 53).</li>
 *   <li>{@link #dropCandidates} — output collector: when non-{@code null}, the
 *       exporter records into it the {@code functorBase()} of every callee at a
 *       composed-eligible site, so a first pass can certify only that small set
 *       instead of every method. {@code null} ⇒ do not collect.</li>
 * </ul>
 */
public final class ExportOptions {

    /** Callees whose divergent clause (6) may be dropped (input; never {@code null}). */
    public final Set<String> droppableCallees;

    /** Eligible-site callee collector, or {@code null} to not collect (output). */
    public final Set<String> dropCandidates;

    public ExportOptions(Set<String> droppableCallees, Set<String> dropCandidates) {
        this.droppableCallees = droppableCallees == null
                ? Collections.<String>emptySet() : droppableCallees;
        this.dropCandidates = dropCandidates;
    }

    /** The strict Def 53 default: drop nothing, collect nothing. */
    public static ExportOptions none() {
        return new ExportOptions(Collections.<String>emptySet(), null);
    }

    /** Drop the certified callees' clause (6); collect nothing (the pass-2 export). */
    public static ExportOptions dropping(Set<String> droppableCallees) {
        return new ExportOptions(droppableCallees, null);
    }

    /** Drop nothing; collect eligible-site candidates into {@code sink} (the pass-1 export). */
    public static ExportOptions collecting(Set<String> sink) {
        return new ExportOptions(Collections.<String>emptySet(), sink);
    }
}
