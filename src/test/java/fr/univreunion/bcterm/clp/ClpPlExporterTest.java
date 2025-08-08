package fr.univreunion.bcterm.clp;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fr.univreunion.bcterm.SharingProgramExample;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.jvm.state.Value;
import junit.framework.TestCase;

public class ClpPlExporterTest extends TestCase {

    public void testExportsSharingExpandClauses() {
        Program program = SharingProgramExample.createSharingProgram();
        runPreliminaryAnalyses(program);

        String prolog = ClpPlExporter.toProlog(program);

        assertTrue(prolog.contains("m_expand(L0, L1, O0, O1) :-"));
        assertTrue(prolog.contains("b_expand_1(L0, L1, O0, O1) :-"));
        assertTrue(prolog.contains("b_expand_2(L0, L1, L0, O0, O1)."));
        // Non-null branch (ifne) tightens S0 >= 1; null-exit branch (ifeq) tightens S0 = 0.
        assertTrue("body branch must constrain the cursor to be non-null", prolog.contains("S0 >= 1"));
        // The post-init fallthrough clause records the strict path-length decrease.
        assertTrue("post-init fallthrough must record L2 strict decrease",
                prolog.matches("(?s).*L2 >= T[0-9]+ \\+ 1.*"));
        assertTrue("loop back-edge must recurse on b_expand_2 with the new (T, T) cursor pair",
                prolog.matches("(?s).*b_expand_2\\(L0, T[0-9]+, T[0-9]+, O0, O1\\).*"));
        assertTrue("constructor summary call must be present in the body",
                prolog.matches("(?s).*m_init\\(S2, S3, T[0-9]+, T[0-9]+\\).*"));
        // A null-exit clause must terminate with O0 = L0, O1 = L1 under S0 = 0.
        assertTrue("a clause for the null-exit branch must bind O0/O1 from L0/L1 under S0 = 0",
                prolog.matches("(?s).*b_expand_[0-9]+\\(L0, L1, L2, S0, O0, O1\\) :-\\n"
                        + "    \\{ .*S0 = 0.*O0 = L0.*O1 = L1.* \\}\\.\\n.*"));
    }

    public void testSharingExportHasNoUndefinedPredicatesOrUnconstrainedBodyArguments() {
        Program program = SharingProgramExample.createSharingProgram();
        runPreliminaryAnalyses(program);

        String prolog = ClpPlExporter.toProlog(program);

        Set<String> defined = predicatesAtClauseHeads(prolog);
        Set<String> referenced = predicateReferences(prolog);
        assertTrue("m_init must be defined when constructor summaries are emitted", defined.contains("m_init"));
        assertTrue("all referenced block predicates must be defined: " + difference(referenced, defined),
                defined.containsAll(referenced));

        for (String clause : prolog.split("\\n\\n+")) {
            if (!clause.startsWith("b_") && !clause.startsWith("m_")) {
                continue;
            }
            assertBodyArgumentsAreBound(clause);
        }
    }

    public void testSharingExportKeepsCompleteCallAndExplicitCalleeEntryClause() {
        Program program = SharingProgramExample.createSharingProgram();
        runPreliminaryAnalyses(program);

        String prolog = ClpPlExporter.toProlog(program);

        assertTrue("call clause must compose caller state with callee summary and continuation",
                prolog.matches("(?s).*b_main_term_2\\([^)]*\\) :-\\n"
                        + "    \\{ [^}]* \\},\\n"
                        + "    m_init\\(S5, S6, T[0-9]+, T[0-9]+\\),\\n"
                        + "    b_main_term_2_k1_3_fallthrough\\([^)]*T[0-9]+[^)]*\\).*"));
        assertTrue("callee summary must expose the constructor entry",
                prolog.matches("(?s).*b_main_term_2\\([^)]*\\) :-\\n"
                        + "    \\{ [^}]* \\},\\n"
                        + "    m_init\\(S5, S6, T[0-9]+, T[0-9]+\\),\\n"
                        + "    b_main_term_2_k1_3_fallthrough\\([^)]*\\).*"));
        assertTrue(prolog.contains("m_init(L0, L1, O0, O1) :-\n"
                + "    b_init_1(L0, L1, O0, O1)."));
    }

    public void testMultiExitCalleeIsRepresentedThroughOneRecursiveSummaryPredicate() {
        Program program = programWithMultiExitCallee();

        String prolog = ClpPlExporter.toProlog(program);

        assertTrue(prolog.contains("m_callee(L0, L1, O0, O1) :-"));
        assertTrue(prolog.contains("b_callee_2(L0, L1, O0, O1) :-"));
        assertTrue(prolog.contains("b_callee_3(L0, L1, O0, O1) :-"));
        assertTrue(prolog.matches("(?s).*b_caller_1\\([^)]*\\) :-\\n"
                + "    \\{ [^}]* \\},\\n"
                + "    m_callee\\(L0, L1, T[0-9]+, T[0-9]+\\),\\n"
                + "    b_caller_1_k3_term\\([^)]*\\).*"));
    }

    public void testBranchesAreEdgeSensitiveForIfEq() {
        Program program = programWithMultiExitCallee();

        String prolog = ClpPlExporter.toProlog(program);

        assertTrue(prolog.matches("(?s).*b_callee_1\\(L0, L1, O0, O1\\) :-\\n"
                + "    \\{ [^}]*L0 >= 1[^}]* \\},\\n"
                + "    b_callee_2\\(L0, L1, O0, O1\\).*"));
        assertTrue(prolog.matches("(?s).*b_callee_1\\(L0, L1, O0, O1\\) :-\\n"
                + "    \\{ [^}]*L0 = 0[^}]* \\},\\n"
                + "    b_callee_3\\(L0, L1, O0, O1\\).*"));
    }

    public void testDirectRecursionIsEncodedAsRecursiveSummaryCall() {
        Program program = new Program("Recursive");
        CFG cfg = new CFG();
        CallInstruction recursive = new CallInstruction("P.self(Object):void");
        BasicBlock block = new BasicBlock(1, Arrays.<BytecodeInstruction>asList(
                new LoadInstruction(0),
                new LoadInstruction(1),
                recursive));
        cfg.addBlock(block);
        program.addMethod("self", "(Object):void", cfg);

        String prolog = ClpPlExporter.toProlog(program);

        assertTrue(prolog.contains("m_self(L0, L1, O0, O1) :-"));
        assertTrue(prolog.matches("(?s).*b_self_1\\(L0, L1, O0, O1\\) :-\\n"
                + "    \\{ [^}]* \\},\\n"
                + "    m_self\\(L0, L1, T[0-9]+, T[0-9]+\\),\\n"
                + "    b_self_1_k3_term\\([^)]*\\).*"));
    }

    public void testMutualRecursionIsEncodedWithoutLocalExpansion() {
        Program program = new Program("Mutual");
        CFG aCfg = new CFG();
        aCfg.addBlock(new BasicBlock(1, Arrays.<BytecodeInstruction>asList(
                new LoadInstruction(0),
                new LoadInstruction(1),
                new CallInstruction("P.b(Object):void"))));
        CFG bCfg = new CFG();
        bCfg.addBlock(new BasicBlock(1, Arrays.<BytecodeInstruction>asList(
                new LoadInstruction(0),
                new LoadInstruction(1),
                new CallInstruction("P.a(Object):void"))));
        program.addMethod("a", "(Object):void", aCfg);
        program.addMethod("b", "(Object):void", bCfg);

        String prolog = ClpPlExporter.toProlog(program);

        assertTrue(prolog.matches("(?s).*b_a_1\\(L0, L1, O0, O1\\) :-\\n"
                + "    \\{ [^}]* \\},\\n"
                + "    m_b\\(L0, L1, T[0-9]+, T[0-9]+\\),\\n"
                + "    b_a_1_k3_term\\([^)]*\\).*"));
        assertTrue(prolog.matches("(?s).*b_b_1\\(L0, L1, O0, O1\\) :-\\n"
                + "    \\{ [^}]* \\},\\n"
                + "    m_a\\(L0, L1, T[0-9]+, T[0-9]+\\),\\n"
                + "    b_b_1_k3_term\\([^)]*\\).*"));
    }

    /**
     * With main_cycle included, the acyclic constraint L2 >= T+1 must still hold
     * for the expand fallthrough clause. main_cycle creates a cyclic structure and
     * calls expand with it — a context-insensitive analysis may incorrectly mark
     * expand's cursor l2 as cyclic, producing the wrong T >= L2 constraint.
     * The new fixpoint pipeline avoids this by starting expand with a non-cyclic
     * entry state regardless of call site.
     */
    public void testExpandConstraintIsNonCyclicEvenWithMainCyclePresent() {
        Program program = SharingProgramExample.createSharingProgram(true);
        runPreliminaryAnalyses(program);

        String prolog = ClpPlExporter.toProlog(program);

        assertTrue("b_expand_5_k1_2_fallthrough must contain L2 >= T[n] + 1 even when main_cycle is present; prolog:\n" + prolog,
                prolog.matches("(?s).*L2 >= T[0-9]+ \\+ 1.*"));
    }

    private static void runPreliminaryAnalyses(Program program) {
        ClpPlAnalysisPipeline.runPreliminaryAnalyses(program);
    }

    private static Program programWithMultiExitCallee() {
        Program program = new Program("MultiExit");
        CFG calleeCfg = new CFG();
        BasicBlock entry = new BasicBlock(1, Arrays.<BytecodeInstruction>asList(
                new LoadInstruction(0),
                new IfEqOfTypeInstruction(Value.NULL)));
        BasicBlock nullExit = new BasicBlock(2, java.util.Collections.<BytecodeInstruction>emptyList());
        BasicBlock nonNullExit = new BasicBlock(3, java.util.Collections.<BytecodeInstruction>emptyList());
        calleeCfg.addBlock(entry);
        calleeCfg.addBlock(nullExit);
        calleeCfg.addBlock(nonNullExit);
        calleeCfg.addEdge(entry, nullExit);
        calleeCfg.addEdge(entry, nonNullExit);
        program.addMethod("callee", "(Object):void", calleeCfg);

        CFG callerCfg = new CFG();
        callerCfg.addBlock(new BasicBlock(1, Arrays.<BytecodeInstruction>asList(
                new LoadInstruction(0),
                new LoadInstruction(1),
                new CallInstruction("P.callee(Object):void"))));
        program.addMethod("caller", "(Object):void", callerCfg);
        return program;
    }

    private static Set<String> predicatesAtClauseHeads(String prolog) {
        Set<String> result = new HashSet<>();
        Matcher matcher = Pattern.compile("(?m)^([bm]_[a-z0-9_]+)\\(").matcher(prolog);
        while (matcher.find()) {
            result.add(matcher.group(1));
        }
        return result;
    }

    private static Set<String> predicateReferences(String prolog) {
        Set<String> result = new HashSet<>();
        Matcher matcher = Pattern.compile("\\b([bm]_[a-z0-9_]+)\\(").matcher(prolog);
        while (matcher.find()) {
            result.add(matcher.group(1));
        }
        return result;
    }

    private static Set<String> difference(Set<String> left, Set<String> right) {
        Set<String> result = new HashSet<>(left);
        result.removeAll(right);
        return result;
    }

    private static void assertBodyArgumentsAreBound(String clause) {
        Matcher body = Pattern.compile("\\n    ([bm]_[a-z0-9_]+)\\(([^)]*)\\)([,\\.])").matcher(clause);
        Set<String> bound = variablesBeforeBodyCall(clause.substring(0, clause.indexOf(":-")));
        while (body.find()) {
            for (String variable : body.group(2).split(",")) {
                String trimmed = variable.trim();
                if (!trimmed.isEmpty()) {
                    assertTrue("unbound input-like body argument " + trimmed + " in\n" + clause,
                            bound.contains(trimmed) || appearsLaterOrHere(clause, body.start(), trimmed));
                    bound.add(trimmed);
                }
            }
        }
    }

    private static boolean appearsLaterOrHere(String clause, int position, String variable) {
        return Pattern.compile("\\b" + Pattern.quote(variable) + "\\b").matcher(clause.substring(position)).find();
    }

    private static Set<String> variablesBeforeBodyCall(String text) {
        Set<String> variables = new HashSet<>();
        Matcher matcher = Pattern.compile("\\b[A-Z][A-Za-z0-9_]*\\b").matcher(text);
        while (matcher.find()) {
            variables.add(matcher.group());
        }
        return variables;
    }
}
