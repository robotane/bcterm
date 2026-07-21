package fr.univreunion.bcterm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Registry of every {@code -D} tuning flag read by BCTerm and by the RaTI
 * engine it embeds/forks ({@code bcterm.*}, {@code rati.*}, {@code binterm.*},
 * {@code sct.*}). A flag set on the command line but absent from this list is
 * <em>rejected at startup</em> instead of being silently ignored — a
 * misspelled safety kill-switch (e.g. {@code bcterm.havocCalleeLocals},
 * {@code rati.noReachFallback}) must fail loudly, not run without the guard
 * the user believes is off (SMELL-03).
 *
 * <p>Escape hatch: {@code -Dbcterm.allowUnknownFlags=true} downgrades the
 * rejection to a warning (e.g. running an older jar against a newer script).
 * Validation only runs in {@link Main}; programmatic users and tests that set
 * properties directly are unaffected.
 */
public final class Flags {

    private Flags() {}

    /** Prefixes this registry owns; anything else (java.*, user -D…) is ignored. */
    private static final String[] PREFIXES = {"bcterm.", "rati.", "binterm.", "sct."};

    private static final Set<String> KNOWN = new LinkedHashSet<String>(Arrays.asList(
            // --- bcterm.* : pipeline, budgets, kill-switches, diagnostics
            "bcterm.abs0Compose",
            "bcterm.acyclicBuiltOnly",
            "bcterm.acyclicList",
            "bcterm.acyclicSkip",
            "bcterm.allowUnknownFlags",
            "bcterm.auditAcyclicWins",
            "bcterm.bottomUpSummary",
            "bcterm.callPreCse",
            "bcterm.ceta",
            "bcterm.composeProfile",
            "bcterm.descentCtxFallback",
            "bcterm.descentCtxValueNames",
            "bcterm.dimProbe",
            "bcterm.divergentDrop",
            "bcterm.dumpRatiDir",
            "bcterm.dumpRatiEntry",
            "bcterm.dumpSafeSkip",
            "bcterm.exportProcs",
            "bcterm.exportThreads",
            "bcterm.forkExport",
            "bcterm.forkExportGcEvery",
            "bcterm.forkExportThreshold",
            "bcterm.forkExportXmx",
            "bcterm.forkJfr",
            "bcterm.gcEveryComposes",
            "bcterm.gcEveryUnits",
            "bcterm.havocCalleeLocals",
            "bcterm.injectSummariesFile",
            "bcterm.localsHardCap",
            "bcterm.maxLocalsTracked",
            "bcterm.memoBypass",
            "bcterm.methodBudget",
            "bcterm.nonTermRealizable",
            "bcterm.numericClosedWorld",
            "bcterm.numericPrefetch",
            "bcterm.plAttribution",
            "bcterm.prepass3proc",
            "bcterm.proofExport",
            "bcterm.proofExportOut",
            "bcterm.proofSplit",
            "bcterm.summaryCacheMax",
            "bcterm.rankGraceMs",
            "bcterm.rankParallel",
            "bcterm.rankThreads",
            "bcterm.ratiCache",
            "bcterm.ratiDebug",
            "bcterm.ratiInProcess",
            "bcterm.ratiJar",
            "bcterm.ratiLib",
            "bcterm.ratiProjectProbeSeconds",
            "bcterm.ratiProjectRace",
            "bcterm.ratiSpawnLog",
            "bcterm.ratiTimeout",
            "bcterm.ratiWallCap",
            "bcterm.recursiveContSummary",
            "bcterm.report",
            "bcterm.reportJson",
            "bcterm.requireSolvers",
            "bcterm.sctClosureMs",
            "bcterm.sctFirst",
            "bcterm.sctMaxArcs",
            "bcterm.sctMaxClosure",
            "bcterm.sctMemo",
            "bcterm.shardSequential",
            "bcterm.sliceOverlap",
            "bcterm.skipAcyclicFragments",
            "bcterm.speculativeAcyclic",
            "bcterm.streamExport",
            "bcterm.streamOverlap",
            "bcterm.streamProbe",
            "bcterm.summaryScc",
            "bcterm.symmetricCtxDiscovery",
            "bcterm.thinMeet",
            "bcterm.timeBuildMethod",
            "bcterm.timeCyclicity",
            "bcterm.timeExport",
            "bcterm.timeMethods",
            "bcterm.timeSct",
            "bcterm.timeSummaries",
            "bcterm.summaryFinalizeProfile",
            "bcterm.summaryFinalizeDump",
            "bcterm.typeReachSharing",
            "bcterm.unchangedMemo",
            "bcterm.unchangedMemoMax",
            "bcterm.unchangedMemoStats",
            // --- rati.* : engine knobs, forwarded to the forked/embedded RaTI
            "rati.binterm",
            "rati.budgetStats",
            "rati.buildBudget",
            "rati.chainGate",
            "rati.chainOnly",
            "rati.checkExact",
            "rati.dumpProjected",
            "rati.exactArith",
            "rati.infeasMemo",
            "rati.invariantMaxLocations",
            "rati.invariantOpBudget",
            "rati.invPlanMemo",
            "rati.lazyInvariants",
            "rati.mphiMaxDepth",
            "rati.mphiWorkBudget",
            "rati.noReachFallback",
            "rati.ntDebug",
            "rati.pricing",
            "rati.projectStack",
            "rati.proveLog",
            "rati.rankingDebug",
            "rati.rankOnce",
            "rati.sccMaxTotalTransitions",
            "rati.sccMaxTransitions",
            "rati.sccMeasure",
            "rati.sccRedundancy",
            "rati.sctFirst",
            "rati.sctLog",
            "rati.skipNonTermination",
            "rati.sparseCharge",
            "rati.summaryMemo",
            "rati.summaryMemoStats",
            "rati.tierTiming",
            "rati.workBudget",
            // --- binterm.* / sct.* : BinTerm and SCT tier budgets
            "binterm.headerMs",
            "binterm.maxGlobalLoc",
            "binterm.tier1Ms",
            "sct.closureMs",
            "sct.maxClosure"));

    /**
     * Validates every set system property under the owned prefixes; on an
     * unknown flag prints the offenders (with a nearest-known suggestion) and
     * exits with status 2, unless {@code -Dbcterm.allowUnknownFlags=true}.
     */
    public static void rejectUnknown() {
        List<String> unknown = new ArrayList<String>();
        for (String key : System.getProperties().stringPropertyNames()) {
            if (!owned(key) || KNOWN.contains(key)) continue;
            String near = nearest(key);
            unknown.add("  -D" + key + (near == null ? "" : "   (did you mean -D" + near + "?)"));
        }
        if (unknown.isEmpty()) return;
        boolean allow = Boolean.getBoolean("bcterm.allowUnknownFlags");
        System.err.println((allow ? "[BCTerm] WARNING: unknown flag(s):"
                                  : "[BCTerm] ERROR: unknown flag(s):"));
        for (String u : unknown) System.err.println(u);
        if (!allow) {
            System.err.println("[BCTerm] a misspelled flag is silently ignored by the code that"
                    + " reads it; refusing to run. Set -Dbcterm.allowUnknownFlags=true to override.");
            System.exit(2);
        }
    }

    private static boolean owned(String key) {
        for (String p : PREFIXES) {
            if (key.startsWith(p)) return true;
        }
        return false;
    }

    /** Nearest known flag within edit distance 3, or null. */
    private static String nearest(String key) {
        String best = null;
        int bestD = 4;
        for (String k : KNOWN) {
            int d = editDistance(key, k, bestD);
            if (d < bestD) { bestD = d; best = k; }
        }
        return best;
    }

    /** Levenshtein distance, cut off at {@code max} (returns {@code max} when exceeded). */
    private static int editDistance(String a, String b, int max) {
        if (Math.abs(a.length() - b.length()) >= max) return max;
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            int rowMin = cur[0];
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
                rowMin = Math.min(rowMin, cur[j]);
            }
            if (rowMin >= max) return max;
            int[] t = prev; prev = cur; cur = t;
        }
        return Math.min(prev[b.length()], max);
    }
}
