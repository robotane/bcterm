package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import fr.univreunion.bcterm.analysis.aliasing.AliasingDomain;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityDomain;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityState;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthDomain;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthState;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthValue;
import fr.univreunion.bcterm.analysis.sharing.SharingDomain;
import fr.univreunion.bcterm.analysis.sharing.SharingState;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.ConstInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.jvm.instruction.NewInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Program;
import junit.framework.TestCase;

public class ProgramSummaryAnalyzerTest extends TestCase {

    public void testComputesMethodSummaryExitState() {
        CFG cfg = new CFG();
        BasicBlock block = new BasicBlock(1, Collections.singletonList(new ConstInstruction()));
        cfg.addBlock(block);

        Program program = new Program("P");
        program.addMethod("m", cfg);

        SummaryRepository<CounterState> summaries =
                new ProgramSummaryAnalyzer<>(new CounterDomain()).analyzeFromSingleEntry(
                        program, "m", new CounterState());

        assertEquals(1, summaries.get("m").getExitState().count);
    }

    public void testMethodSummaryKeepsIntraproceduralResult() {
        CFG cfg = new CFG();
        BasicBlock block = new BasicBlock(1, Collections.singletonList(new ConstInstruction()));
        cfg.addBlock(block);

        Program program = new Program("P");
        program.addMethod("m", cfg);

        SummaryRepository<CounterState> summaries =
                new ProgramSummaryAnalyzer<>(new CounterDomain()).analyzeFromSingleEntry(
                        program, "m", new CounterState());

        MethodSummary<CounterState> summary = summaries.get("m");
        assertNotNull(summary.getAnalysisResult());
        assertEquals(1, summary.getAnalysisResult().getBlockExits().get(block).count);
    }

    public void testTransferCanReadPreviouslyComputedSummary() {
        Program program = new Program("P");

        CFG calleeCfg = new CFG();
        BasicBlock calleeBlock = new BasicBlock(1, Collections.singletonList(new ConstInstruction()));
        calleeCfg.addBlock(calleeBlock);
        program.addMethod("callee", calleeCfg);

        CFG callerCfg = new CFG();
        CallInstruction call = new CallInstruction("P.callee():void");
        call.setProgram(program);
        BasicBlock callerBlock = new BasicBlock(1, Collections.singletonList(call));
        callerCfg.addBlock(callerBlock);
        program.addMethod("caller", callerCfg);

        Map<String, CounterState> entries = new LinkedHashMap<>();
        entries.put("callee", new CounterState());
        entries.put("caller", new CounterState());

        SummaryRepository<CounterState> summaries =
                new ProgramSummaryAnalyzer<>(new CounterDomain()).analyze(program, entries);

        assertEquals(1, summaries.get("callee").getExitState().count);
        assertEquals(1, summaries.get("caller").getExitState().summarySeen);
    }

    public void testAliasingDomainInstantiatesCallSummaryReturn() {
        Program program = programWithIdentityCallee("Object");

        Map<String, AliasingState> entries = new LinkedHashMap<>();
        entries.put("callee", new AliasingState());
        entries.put("caller", new AliasingState());

        SummaryRepository<AliasingState> summaries = new ProgramSummaryAnalyzer<>(new AliasingDomain())
                .analyze(program, entries);

        AliasingState callerExit = summaries.get("caller").getExitState();
        assertEquals(1, callerExit.getStackSize());
        assertTrue(callerExit.areAliases("l1", "s0"));
    }

    public void testSharingDomainInstantiatesCallSummaryReturn() {
        Program program = programWithIdentityCallee("Object");

        Map<String, SharingState> entries = new LinkedHashMap<>();
        entries.put("callee", new SharingState());
        entries.put("caller", new SharingState());

        SummaryRepository<SharingState> summaries = new ProgramSummaryAnalyzer<>(new SharingDomain())
                .analyze(program, entries);

        SharingState callerExit = summaries.get("caller").getExitState();
        assertEquals(1, callerExit.getStackSize());
        assertTrue(callerExit.mayShare("l1", "s0"));
    }

    public void testCyclicityDomainInstantiatesCallSummaryReturn() {
        Program program = programWithCyclicReturningCallee();

        Map<String, CyclicityState> entries = new LinkedHashMap<>();
        CyclicityState calleeEntry = new CyclicityState();
        calleeEntry.addPossiblyCyclic("l1");
        entries.put("callee", calleeEntry);
        entries.put("caller", new CyclicityState());

        SummaryRepository<CyclicityState> summaries = new ProgramSummaryAnalyzer<>(new CyclicityDomain())
                .analyze(program, entries);

        CyclicityState callerExit = summaries.get("caller").getExitState();
        assertEquals(1, callerExit.getStackSize());
        assertTrue(callerExit.isPossiblyCyclic("s0"));
    }

    public void testPathLengthDomainInstantiatesCallSummaryReturn() {
        Program program = programWithReferenceIdentityCallee();

        Map<String, PathLengthState> entries = new LinkedHashMap<>();
        entries.put("callee", new PathLengthState());
        entries.put("caller", new PathLengthState());

        SummaryRepository<PathLengthState> summaries = new ProgramSummaryAnalyzer<>(new PathLengthDomain())
                .analyze(program, entries);

        PathLengthState callerExit = summaries.get("caller").getExitState();
        assertEquals(1, callerExit.getStackSize());
        assertEquals(PathLengthValue.ONE, callerExit.getPathLength("s0"));
    }

    private Program programWithIdentityCallee(String returnType) {
        Program program = new Program("P");

        CFG calleeCfg = new CFG();
        calleeCfg.addBlock(new BasicBlock(1, Collections.singletonList(new LoadInstruction(1))));
        program.addMethod("callee", "(Object):" + returnType, calleeCfg);

        CFG callerCfg = new CFG();
        java.util.List<BytecodeInstruction> callerInstructions = new java.util.ArrayList<>();
        callerInstructions.add(new LoadInstruction(0));
        callerInstructions.add(new LoadInstruction(1));
        CallInstruction call = new CallInstruction("P.callee(Object):" + returnType);
        call.setProgram(program);
        callerInstructions.add(call);
        callerCfg.addBlock(new BasicBlock(1, callerInstructions));
        program.addMethod("caller", callerCfg);

        return program;
    }

    private Program programWithCyclicReturningCallee() {
        return programWithIdentityCallee("Object");
    }

    private Program programWithReferenceIdentityCallee() {
        Program program = new Program("P");

        CFG calleeCfg = new CFG();
        calleeCfg.addBlock(new BasicBlock(1, Collections.singletonList(new LoadInstruction(1))));
        program.addMethod("callee", "(Object):Object", calleeCfg);

        CFG callerCfg = new CFG();
        java.util.List<BytecodeInstruction> callerInstructions = new java.util.ArrayList<>();
        callerInstructions.add(new NewInstruction("P"));
        callerInstructions.add(new NewInstruction("P"));
        CallInstruction call = new CallInstruction("P.callee(Object):Object");
        call.setProgram(program);
        callerInstructions.add(call);
        callerCfg.addBlock(new BasicBlock(1, callerInstructions));
        program.addMethod("caller", callerCfg);

        return program;
    }

    private static final class CounterState {
        private int count;
        private int summarySeen;

        private CounterState copy() {
            CounterState copy = new CounterState();
            copy.count = count;
            copy.summarySeen = summarySeen;
            return copy;
        }

        @Override
        public boolean equals(Object obj) {
            if (!(obj instanceof CounterState)) {
                return false;
            }
            CounterState other = (CounterState) obj;
            return count == other.count && summarySeen == other.summarySeen;
        }

        @Override
        public int hashCode() {
            return count * 31 + summarySeen;
        }
    }

    private static final class CounterDomain implements AbstractDomain<CounterState> {
        @Override
        public CounterState copy(CounterState state) {
            return state.copy();
        }

        @Override
        public CounterState join(CounterState left, CounterState right) {
            CounterState result = new CounterState();
            result.count = Math.max(left.count, right.count);
            result.summarySeen = Math.max(left.summarySeen, right.summarySeen);
            return result;
        }

        @Override
        public boolean same(CounterState left, CounterState right) {
            return left.equals(right);
        }

        @Override
        public CounterState transfer(BytecodeInstruction instruction, CounterState input, AnalysisContext context) {
            CounterState output = input.copy();
            if (instruction instanceof ConstInstruction) {
                output.count++;
            } else if (instruction instanceof CallInstruction && context.hasSummaries()) {
                MethodSummary<CounterState> summary = context.<CounterState>getSummaries().get("callee");
                if (summary != null) {
                    output.summarySeen = summary.getExitState().count;
                }
            }
            return output;
        }
    }
}
