package fr.univreunion.bcterm.solver;

import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/**
 * CI sentinel (audit T2). The bulk of the solver-dependent suite guards itself
 * with {@code assumeTrue(...isAvailable())}, so the build stays GREEN even when
 * cTI / SWI-Prolog, RaTI, iRankFinder or KoAT are all absent — i.e. a green CI
 * can prove nothing. This sentinel makes that explicit: with
 * {@code -Dbcterm.requireSolvers=true} (set in the CI that is supposed to
 * exercise the provers) it FAILS, listing every missing backend, instead of
 * letting dozens of tests skip silently. Without the flag (default local dev) it
 * skips itself, so it never blocks a machine that simply hasn't built every
 * solver.
 */
public class SolverAvailabilitySentinelTest {

    @Test
    public void requiredSolversArePresentWhenCiDemandsThem() {
        assumeTrue("set -Dbcterm.requireSolvers=true in CI to enforce solver presence",
                Boolean.getBoolean("bcterm.requireSolvers"));

        List<String> missing = new ArrayList<String>();
        if (BinTermProver.findCtiSrc() == null) missing.add("cTI (SWI-Prolog source not found)");
        if (!RatiProver.isAvailable())          missing.add("RaTI (solvers/rati/target/rati.jar — mvn package)");
        if (!IRankFinderProver.isAvailable())   missing.add("iRankFinder (Docker image)");
        if (!KoatProver.isAvailable())          missing.add("KoAT2 (solvers/koat/koat2)");

        if (!missing.isEmpty()) {
            fail("bcterm.requireSolvers=true but these backends are missing — the "
                    + "solver-dependent suite would silently skip: " + missing);
        }
    }
}
