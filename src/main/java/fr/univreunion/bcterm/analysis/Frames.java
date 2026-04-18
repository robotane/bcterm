package fr.univreunion.bcterm.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLengthInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLoadInstruction;
import fr.univreunion.bcterm.bytecode.ArrayStoreInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.CatchInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.NewArrayInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.ShrInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;

/**
 * Shared per-block frame layout for the intraprocedural bytecode analyses:
 * how many locals and how many operand-stack entries are live at each block
 * entry, propagated over the CFG by simulating the stack effect of every
 * instruction. Formerly copy-pasted verbatim into the sharing, aliasing and
 * cyclicity analyses (SMELL-02); a bug fixed in one
 * copy silently survived in the others — see {@link #initialLocalTypes}.
 */
public final class Frames {

    private Frames() {}

    /**
     * Frame layout {@code {nLocals, mStack}} at the entry of every block
     * reachable from {@code entry}, starting from {@code {initLocals, 0}}.
     */
    public static Map<BasicBlock, int[]> computeFrames(CFG cfg, BasicBlock entry, int initLocals) {
        Map<BasicBlock, int[]> frameAt = new LinkedHashMap<BasicBlock, int[]>();
        frameAt.put(entry, new int[]{initLocals, 0});

        Deque<BasicBlock> queue = new ArrayDeque<BasicBlock>();
        queue.add(entry);

        while (!queue.isEmpty()) {
            BasicBlock block = queue.poll();
            int[] frame = frameAt.get(block);
            int[] exit = simulateCounts(block.getInstructions(), frame[0], frame[1]);
            for (BasicBlock succ : cfg.successorsOf(block)) {
                if (!frameAt.containsKey(succ)) {
                    frameAt.put(succ, new int[]{exit[0], exit[1]});
                    queue.add(succ);
                }
            }
        }
        return frameAt;
    }

    /**
     * Declared types of the locals at method entry: the receiver slot (absent
     * for a static method), then the formal parameter types parsed from the
     * signature, padded with {@code null} (= unknown, treated as a reference)
     * up to {@code initLocals}.
     */
    public static List<String> initialLocalTypes(Method method, int initLocals) {
        List<String> types = new ArrayList<String>();
        // Static detection via access flags (Method.isStatic), not a name
        // heuristic: a non-"main" static method must not get a phantom receiver
        // slot — the shift would land a primitive parameter type on a reference
        // slot. Mirrors the ClpPlExporter.computeInitLocals fix; the stale
        // startsWith("main") copy lingered in the cyclicity analysis until the
        // De-duplication.
        boolean isStatic = method.isStatic();
        if (!isStatic) types.add(null);

        String sig = method.getSignature();
        int open = sig == null ? -1 : sig.indexOf('(');
        int close = sig == null ? -1 : sig.indexOf(')');
        if (open >= 0 && close > open + 1) {
            String params = sig.substring(open + 1, close).trim();
            if (!params.isEmpty()) {
                for (String p : params.split(",")) types.add(p.trim());
            }
        }
        while (types.size() < initLocals) types.add(null);
        return types;
    }

    /**
     * Net stack effect of a block: locals/stack counts after executing
     * {@code instrs} from a frame of {@code nLocals} locals and {@code mStack}
     * stack entries.
     */
    public static int[] simulateCounts(List<BytecodeInstruction> instrs, int nLocals, int mStack) {
        for (BytecodeInstruction instr : instrs) {
            if (instr instanceof LoadInstruction) {
                int idx = ((LoadInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
                mStack++;
            } else if (instr instanceof StoreInstruction) {
                int idx = ((StoreInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof NewInstruction
                    || instr instanceof ConstInstruction
                    || instr instanceof DupInstruction) {
                mStack++;
            } else if (instr instanceof StackShuffleInstruction) {
                mStack += ((StackShuffleInstruction) instr).stackDelta();
            } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
                /* net 0 */
            } else if (instr instanceof CatchInstruction) {
                mStack = 1;
            } else if (instr instanceof PopInstruction) {
                mStack = Math.max(0, mStack - ((PopInstruction) instr).getCount());
            } else if (instr instanceof PutFieldInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof AddInstruction || instr instanceof SubInstruction || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IncInstruction) {
                int idx = ((IncInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
            } else if (instr instanceof IfEqOfTypeInstruction
                    || instr instanceof IfNeOfTypeInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IfCmpInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof ArrayLengthInstruction) {
                /* net 0 */
            } else if (instr instanceof NewArrayInstruction) {
                mStack = Math.max(0, mStack - ((NewArrayInstruction) instr).getDimensions() + 1);
            } else if (instr instanceof ArrayLoadInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof ArrayStoreInstruction) {
                mStack = Math.max(0, mStack - 3);
            } else if (instr instanceof GetStaticInstruction) {
                mStack++;
            } else if (instr instanceof PutStaticInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                mStack = Math.max(0, mStack - call.getActualCount());
                if (!"void".equals(call.getReturnType())) mStack++;
            }
        }
        return new int[]{nLocals, mStack};
    }
}
