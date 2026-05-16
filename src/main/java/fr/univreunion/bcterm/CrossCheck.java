package fr.univreunion.bcterm;

import java.io.File;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.IRankFinderProver;
import fr.univreunion.bcterm.solver.NegativeRecursionGuard;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Backend cross-validation ({@code --cross-check}), extracted from {@link Main}
 * (SMELL-01). A separate read-only mode: it compares the verdicts of the available
 * backends and classifies where each TERMINATES verdict's support rests; it never
 * changes a verdict.
 */
final class CrossCheck {

    private CrossCheck() {}

    /** Where a method's TERMINATES verdict's support rests (backend cross-validation). */
    enum Trust {
        /** A sound prover (RaTI / iRF) proved it — fully confirmed. */
        SOUND_BACKED,
        /** Only the affine backend proves it AND it is within the domain guard. */
        AFFINE_ONLY,
        /** Affine-backend-only but the domain guard flags it — not taken by the portfolio. */
        AFFINE_DECLINED,
        /** No backend proves it (honest UNKNOWN). */
        UNKNOWN
    }

    /**
     * Pure support classification. A sound proof is decisive; otherwise an
     * affine-backend-only proof is taken when the domain guard clears it, and declined
     * when the guard flags it; nothing proving it is UNKNOWN. {@link Trust#AFFINE_ONLY}
     * marks verdicts worth confirming separately.
     */
    static Trust classifyTrust(boolean soundYes, boolean affineYes, boolean guardFlag) {
        if (soundYes) return Trust.SOUND_BACKED;
        if (affineYes && !guardFlag) return Trust.AFFINE_ONLY;
        if (affineYes) return Trust.AFFINE_DECLINED;
        return Trust.UNKNOWN;
    }

    /**
     * Pure disagreement decision: some backend reports the method TERMINATES on its
     * default, UNCONDITIONAL predicate ({@code affineYes} from cTI or {@code soundYes}
     * from RaTI/iRF) <em>and</em> a sound prover disproves the very same ITS
     * ({@code ratiNonTerm} from RaTI's recurrent-set engine or {@code irfNonTerm} from
     * iRF's {@code -nt} engine). Triggering on {@code soundYes} too — not only
     * {@code affineYes} — is what subjects the RaTI-only YESs (the ones most exposed to a
     * RaTI-specific unsoundness, since RaTI proves strictly more than cTI) to the
     * non-termination probe; it also flags RaTI proving non-terminating an ITS it itself
     * ranked. A conditional acyclic-input proof is excluded by construction: both
     * {@code affineYes} and {@code soundYes} use the default (full-ITS) predicate here.
     */
    static boolean isDisagreement(boolean affineYes, boolean soundYes,
            boolean ratiNonTerm, boolean irfNonTerm) {
        return (affineYes || soundYes) && (ratiNonTerm || irfNonTerm);
    }

    /**
     * Backend cross-validation. For each method it compares the sources of a TERMINATES
     * verdict and classifies where its support rests:
     * <ul>
     *   <li>a sound prover (RaTI, then iRF) — a ranking certificate;</li>
     *   <li>the affine CLP(PL) backend (cTI) on the default-context predicate;</li>
     *   <li>{@link NegativeRecursionGuard} — the domain guard the portfolio uses to
     *       confine the affine backend to the non-negative recursion class.</li>
     * </ul>
     * It reports how many TERMINATES verdicts rest on the affine backend alone
     * ({@link Trust#AFFINE_ONLY}, worth confirming separately) and flags
     * <b>disagreements</b>: a sound prover disproving the very ITS the affine backend
     * reports terminating. RaTI's recurrent-set engine drives this channel (iRF's
     * {@code -nt} engine is inert on these path-length ITSs), e.g. on the divergent
     * self-recursion {@code SlotCat2.spin}. Only the affine backend's UNCONDITIONAL
     * (default-predicate) proof participates — a conditional acyclic-input proof has a
     * different premise than a full-ITS non-termination witness, so it is excluded by
     * construction.
     */
    static void run(Program program, File plFile, ItsExporter.Result its,
            BinTermProver cti, IRankFinderProver irf, RatiProver rati,
            boolean irfAvailable, String methodFilter) {
        boolean ctiAvailable = BinTermProver.findCtiSrc() != null;
        System.out.println("=== Backend cross-validation (affine CLP(PL) vs in-house provers) ===");
        if (its == null) {
            System.out.println("[cross-check] no ITS available; aborting.");
            return;
        }
        if (!ctiAvailable) {
            System.out.println("[cross-check] affine backend (cTI) unavailable — nothing to cross-validate; aborting.");
            return;
        }
        int affineOnly = 0, disagreements = 0, audited = 0;
        for (Method m : program.getMethods().values()) {
            if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
            if (m.isUnsupported()) continue;
            audited++;
            String name = m.presentationName();

            // The closed-world guaranteed-context functor is an UNCONDITIONAL RaTI proof
            // (Sharing.iter): fold it into soundYes so the sentinel SEES the new YES, and
            // probe ITS ITS for non-termination too — a sound prover refuting the very
            // sub-system RaTI ranked would expose an unsound guaranteed abstraction.
            String gEntry = its.guaranteedEntryByMethod.get(name);
            boolean guaranteedYes = gEntry != null
                    && RankingCascade.proveRatiFrom(rati, its, gEntry) == TerminationResult.TERMINATES;
            boolean soundYes = RankingCascade.proveRanking(rati, its, name) == TerminationResult.TERMINATES
                    || (irfAvailable && RankingCascade.proveIrf(irf, its, name, true) == TerminationResult.TERMINATES)
                    || guaranteedYes;
            boolean affineYes = cti.prove(plFile, Main.methodPredicate(m)) == TerminationResult.TERMINATES;
            boolean guardFlag = NegativeRecursionGuard.mayRecurseNegative(
                    its.its, its.entryByMethod.get(name));
            // Disagreement channel (see isDisagreement): a sound prover disproving the
            // very ITS some backend reports terminating. Triggered on soundYes too, so
            // the RaTI-only YESs receive the non-termination probe. The probes are run
            // lazily only when there is a YES to contradict.
            boolean disagreement = (affineYes || soundYes)
                    && (isDisagreement(affineYes, soundYes,
                            RankingCascade.proveRatiNonTerm(rati, its, name),
                            RankingCascade.proveIrfNonTerm(irf, its, name, irfAvailable))
                        || (guaranteedYes && isDisagreement(false, true,
                            RankingCascade.proveRatiNonTermFrom(rati, its, gEntry),
                            RankingCascade.proveIrfNonTermFrom(irf, its, gEntry, irfAvailable))));

            Trust trust = classifyTrust(soundYes, affineYes, guardFlag);
            if (trust == Trust.AFFINE_ONLY) affineOnly++;
            if (disagreement) disagreements++;

            String tag = disagreement ? "  <-- DISAGREEMENT (sound prover disproves the shared ITS)" : "";
            System.out.printf("[cross-check] %-40s sound=%-3s affine=%-3s domain=%-8s -> %s%s%n",
                    m.displayName(),
                    soundYes ? "YES" : "-", affineYes ? "YES" : "-",
                    guardFlag ? "outside" : "ok", trust, tag);
        }
        System.out.println("-------------------------------------------------------------------------");
        System.out.printf("[cross-check] audited %d method(s): affine-only support = %d, "
                + "disagreements = %d%n", audited, affineOnly, disagreements);
        if (disagreements > 0) {
            System.out.println("[cross-check] DISAGREEMENT: a sound prover disproves an ITS the affine "
                    + "backend reports terminating — review (the portfolio takes the affine verdict only "
                    + "within its guarded domain).");
        } else if (affineOnly == 0) {
            System.out.println("[cross-check] OK: every TERMINATES is confirmed by a sound prover or lies "
                    + "within the affine backend's guarded domain.");
        } else {
            System.out.println("[cross-check] NOTE: " + affineOnly + " TERMINATES rest on the affine backend "
                    + "alone (guard-cleared, sound-unconfirmed).");
        }
    }
}
