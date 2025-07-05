package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.AliasingAnalysisEngine;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityAnalysisEngine;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityState;
import fr.univreunion.bcterm.jvm.instruction.AddInstruction;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.ConstInstruction;
import fr.univreunion.bcterm.jvm.instruction.DupInstruction;
import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.jvm.instruction.NewInstruction;
import fr.univreunion.bcterm.jvm.instruction.PutFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.StoreInstruction;

/**
 * Abstract interpreter for the path-length domain.
 *
 * Implements the transfer function for each JVM instruction.
 * For each instruction the rule is:
 *
 *   load i       : PL(s_new) = PL(l_i)
 *   store i      : PL(l_i)   = PL(s_top)
 *   dup          : PL(s_new) = PL(s_top)
 *   new C        : PL(s_new) = 1  (fresh object, all fields null)
 *   getfield f   : PL(s_new) = (PL(obj) == ω) ? ω : max(0, PL(obj) - 1)
 *   putfield f   : PL(obj)   = max(PL(obj), PL(val)+1)
 *                  if obj is possibly cyclic (cyclicity analysis): PL(obj) = ω
 *                  aliases of obj inherit the new PL
 *   const        : PL = 0  (null / integer)
 *   add          : PL = 0  (integer arithmetic)
 *   ifeq/ifne    : pop stack
 *   call         : pop receiver+params; if non-void push ω (conservative)
 *
 * Cyclicity and aliasing information from their respective analyses are
 * consulted at putfield and getfield to maintain soundness.
 */
public class PathLengthAbstractInterpreter {

    public static PathLengthState execute(BytecodeInstruction instruction,
            PathLengthState state, String currentMethodCall) {

        if (instruction instanceof LoadInstruction)
            handleLoad((LoadInstruction) instruction, state);
        else if (instruction instanceof StoreInstruction)
            handleStore((StoreInstruction) instruction, state);
        else if (instruction instanceof DupInstruction)
            handleDup(state);
        else if (instruction instanceof NewInstruction)
            handleNew(state);
        else if (instruction instanceof GetFieldInstruction)
            handleGetField(state, currentMethodCall, instruction);
        else if (instruction instanceof PutFieldInstruction)
            handlePutField(state, currentMethodCall, instruction);
        else if (instruction instanceof ConstInstruction)
            handleConst(state);
        else if (instruction instanceof AddInstruction)
            handleAdd(state);
        else if (instruction instanceof IfEqOfTypeInstruction)
            handleIfEq(state);
        else if (instruction instanceof IfNeOfTypeInstruction)
            handleIfNe(state);
        else if (instruction instanceof CallInstruction)
            handleCall((CallInstruction) instruction, state);

        return state;
    }

    // ---- Individual handlers ------------------------------------------

    private static void handleLoad(LoadInstruction instruction, PathLengthState state) {
        String localVar = "l" + instruction.getIndex();
        String stackVar = "s" + state.getStackSize();
        state.pushToStack(stackVar);
        state.setPathLength(stackVar, state.getPathLength(localVar));
    }

    private static void handleStore(StoreInstruction instruction, PathLengthState state) {
        String stackVar = state.popFromStack();
        String localVar = "l" + instruction.getIndex();
        state.setPathLength(localVar, state.getPathLength(stackVar));
        state.removePathLength(stackVar);
    }

    private static void handleDup(PathLengthState state) {
        String topVar  = state.peekStack();
        String newVar  = "s" + state.getStackSize();
        state.pushToStack(newVar);
        state.setPathLength(newVar, state.getPathLength(topVar));
    }

    private static void handleNew(PathLengthState state) {
        String newVar = "s" + state.getStackSize();
        state.pushToStack(newVar);
        // A freshly allocated object has all fields set to null (PL=0),
        // so its own PL = 1 + max(PL of fields) = 1 + 0 = 1.
        state.setPathLength(newVar, PathLengthValue.ONE);
    }

    private static void handleGetField(PathLengthState state,
            String currentMethodCall, BytecodeInstruction instruction) {
        String objVar    = state.popFromStack();
        String resultVar = "s" + state.getStackSize();
        state.pushToStack(resultVar);

        PathLengthValue objPL   = state.getPathLength(objVar);
        boolean         cyclic  = isPossiblyCyclic(objVar, currentMethodCall, instruction);

        // Following a field is one step deeper; PL decreases by 1.
        // If the object is cyclic or unbounded, the field content is also ω.
        PathLengthValue resultPL = (cyclic || objPL.isOmega())
                ? PathLengthValue.OMEGA
                : objPL.decrement();

        state.setPathLength(resultVar, resultPL);
        state.removePathLength(objVar);
    }

    private static void handlePutField(PathLengthState state,
            String currentMethodCall, BytecodeInstruction instruction) {
        String valueVar = state.popFromStack();
        String objVar   = state.popFromStack();

        PathLengthValue valuePL = state.getPathLength(valueVar);
        PathLengthValue objPL   = state.getPathLength(objVar);

        // After o.f = v: PL(o) ≥ 1 + PL(v), kept monotone via lub.
        PathLengthValue newObjPL = objPL.lub(valuePL.increment());

        // If the cyclicity analysis says the object is now cyclic, bound = ω.
        if (isPossiblyCyclic(objVar, currentMethodCall, instruction))
            newObjPL = PathLengthValue.OMEGA;

        state.setPathLength(objVar, newObjPL);

        // Definite aliases of obj must carry the same path-length.
        for (String alias : getAliasesOf(objVar, currentMethodCall, instruction))
            state.setPathLength(alias, newObjPL);

        state.removePathLength(valueVar);
        state.removePathLength(objVar);
    }

    private static void handleConst(PathLengthState state) {
        String constVar = "s" + state.getStackSize();
        state.pushToStack(constVar);
        state.setPathLength(constVar, PathLengthValue.ZERO);  // null or int literal
    }

    private static void handleAdd(PathLengthState state) {
        String op2 = state.popFromStack();
        String op1 = state.popFromStack();
        String res = "s" + state.getStackSize();
        state.removePathLength(op2);
        state.removePathLength(op1);
        state.pushToStack(res);
        state.setPathLength(res, PathLengthValue.ZERO);  // integer result
    }

    private static void handleIfEq(PathLengthState state) {
        String top = state.popFromStack();
        state.removePathLength(top);
    }

    private static void handleIfNe(PathLengthState state) {
        String top = state.popFromStack();
        state.removePathLength(top);
    }

    private static void handleCall(CallInstruction instruction, PathLengthState state) {
        int paramCount = instruction.getParameterCount();
        List<String> popped = new ArrayList<>();
        for (int i = 0; i < paramCount + 1; i++) {
            if (state.isStackEmpty()) break;
            String p = state.popFromStack();
            popped.add(p);
        }
        for (String p : popped) state.removePathLength(p);

        if (!instruction.getReturnType().equals("void")) {
            String resultVar = "s" + state.getStackSize();
            state.pushToStack(resultVar);
            // Conservative over-approximation for the callee's return value.
            state.setPathLength(resultVar, PathLengthValue.OMEGA);
        }
    }

    // ---- Helpers: consult prior analyses ------------------------------

    private static boolean isPossiblyCyclic(String varName, String methodCallId,
            BytecodeInstruction instruction) {
        Map<BytecodeInstruction, CyclicityState> map =
                CyclicityAnalysisEngine.getMethodInstructionStates(methodCallId);
        if (map == null) return false;
        CyclicityState cs = map.get(instruction);
        return cs != null && cs.isPossiblyCyclic(varName);
    }

    private static Set<String> getAliasesOf(String varName, String methodCallId,
            BytecodeInstruction instruction) {
        Map<BytecodeInstruction, AliasingState> map =
                AliasingAnalysisEngine.getMethodInstructionStates(methodCallId);
        if (map == null) return new HashSet<>();
        AliasingState as = map.get(instruction);
        return as != null ? as.getAliasesOf(varName) : new HashSet<>();
    }
}
