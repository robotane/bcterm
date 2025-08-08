package fr.univreunion.bcterm.clp;

import fr.univreunion.bcterm.program.Program;

/**
 * Compiles a path-length analysed program into a CLP(PL) program suitable
 * for a Prolog/CLP termination prover (BinTerm or cTI).
 *
 * <p>Def 53 of Spoto-Mesnard-Payet TOPLAS 2010, p.43, builds one Prolog
 * predicate per block of each method, with six families of clauses:
 * <ol>
 *   <li>fact for the empty body of a block;</li>
 *   <li>sequencing within a block;</li>
 *   <li>fall-through between blocks;</li>
 *   <li>conditional branches;</li>
 *   <li>complete (terminating) calls;</li>
 *   <li><strong>divergent calls</strong> — the clause that lets the prover
 *       observe a method that may not return.</li>
 * </ol>
 *
 * <p>BCTerm's legacy {@code ClpPlExporter} omits clause family #6 — adding
 * it back is required for the soundness of the CLP-level termination proof.
 * Phase 5 implements all six families verbatim from Def 53.
 */
public final class ClpPlExporter {

    private ClpPlExporter() {}

    /**
     * Emits the CLP(PL) program for {@code program}, given a path-length
     * solution. Phase 0 stub — returns a placeholder Prolog comment so the
     * pipeline plumbing is testable end-to-end without a working analysis.
     */
    public static String export(Program program) {
        StringBuilder sb = new StringBuilder();
        sb.append("% CLP(PL) program for ").append(program.getName()).append('\n');
        sb.append("% TODO Phase 5 — clauses #1..#6 of Def 53 of Spoto-Mesnard-Payet TOPLAS 2010\n");
        return sb.toString();
    }
}
