package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.HashSet;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.AliasingDomain;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.jvm.instruction.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import junit.framework.TestCase;

public class ControlFlowWorklistAnalyzerTest extends TestCase {

    public void testPropagatesUntilLoopFixpointWithoutJvmExecution() {
        CFG cfg = new CFG();
        BasicBlock b1 = new BasicBlock(1, java.util.Collections.singletonList(new MarkerInstruction("a")));
        BasicBlock b2 = new BasicBlock(2, java.util.Collections.singletonList(new MarkerInstruction("b")));
        cfg.addBlock(b1);
        cfg.addBlock(b2);
        cfg.addEdge(b1, b2);
        cfg.addEdge(b2, b2);

        Program program = new Program("P");
        program.addMethod("m", cfg);
        Method method = program.getMethod("m");

        ControlFlowAnalysisResult<MarkerState> result =
                new ControlFlowWorklistAnalyzer<>(new MarkerDomain()).analyze(program, method, new MarkerState());

        assertTrue(result.getBlockEntries().get(b1).markers.isEmpty());
        assertTrue(result.getBlockEntries().get(b2).markers.contains("a"));
        assertTrue(result.getBlockExits().get(b2).markers.contains("a"));
        assertTrue(result.getBlockExits().get(b2).markers.contains("b"));
    }

    public void testAliasingDomainRunsOnCfgWithoutConcreteJvmState() {
        CFG cfg = new CFG();
        java.util.List<BytecodeInstruction> instructions = new java.util.ArrayList<>();
        instructions.add(new LoadInstruction(0));
        instructions.add(new StoreInstruction(1));
        BasicBlock block = new BasicBlock(1, instructions);
        cfg.addBlock(block);

        Program program = new Program("P");
        program.addMethod("m", cfg);
        Method method = program.getMethod("m");

        ControlFlowAnalysisResult<AliasingState> result =
                new ControlFlowWorklistAnalyzer<>(new AliasingDomain()).analyze(program, method, new AliasingState());

        assertTrue(result.getBlockExits().get(block).areAliases("l0", "l1"));
    }

    public void testDomainCanSpecializeTransferOnCfgEdges() {
        CFG cfg = new CFG();
        BasicBlock b1 = new BasicBlock(1, java.util.Collections.singletonList(new MarkerInstruction("a")));
        BasicBlock b2 = new BasicBlock(2, java.util.Collections.emptyList());
        cfg.addBlock(b1);
        cfg.addBlock(b2);
        cfg.addEdge(b1, b2);

        Program program = new Program("P");
        program.addMethod("m", cfg);
        Method method = program.getMethod("m");

        ControlFlowAnalysisResult<MarkerState> result =
                new ControlFlowWorklistAnalyzer<>(new EdgeMarkerDomain()).analyze(program, method, new MarkerState());

        assertTrue(result.getBlockEntries().get(b2).markers.contains("a"));
        assertTrue(result.getBlockEntries().get(b2).markers.contains("edge:1->2"));
    }

    private static final class MarkerInstruction extends BytecodeInstruction {
        private final String marker;

        private MarkerInstruction(String marker) {
            this.marker = marker;
        }

        private String getMarker() {
            return marker;
        }

        @Override
        public boolean execute(fr.univreunion.bcterm.jvm.state.JVMState state) {
            throw new UnsupportedOperationException("This test instruction must not be concretely executed");
        }

        @Override
        public String toString() {
            return marker;
        }
    }

    private static final class MarkerState {
        private final Set<String> markers = new HashSet<>();

        private MarkerState copy() {
            MarkerState copy = new MarkerState();
            copy.markers.addAll(markers);
            return copy;
        }
    }

    private static class MarkerDomain implements AbstractDomain<MarkerState> {
        @Override
        public MarkerState copy(MarkerState state) {
            return state.copy();
        }

        @Override
        public MarkerState join(MarkerState left, MarkerState right) {
            MarkerState joined = left.copy();
            joined.markers.addAll(right.markers);
            return joined;
        }

        @Override
        public boolean same(MarkerState left, MarkerState right) {
            return left.markers.equals(right.markers);
        }

        @Override
        public MarkerState transfer(BytecodeInstruction instruction, MarkerState input, AnalysisContext context) {
            MarkerState output = input.copy();
            output.markers.add(((MarkerInstruction) instruction).getMarker());
            return output;
        }
    }

    private static final class EdgeMarkerDomain extends MarkerDomain {
        @Override
        public MarkerState transferEdge(BasicBlock from, BasicBlock to, MarkerState input, AnalysisContext context) {
            MarkerState output = input.copy();
            output.markers.add("edge:" + from.getId() + "->" + to.getId());
            return output;
        }
    }
}
