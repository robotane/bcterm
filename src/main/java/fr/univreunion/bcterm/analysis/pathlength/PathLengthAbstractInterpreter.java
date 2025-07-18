package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayList;
import java.util.HashMap;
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
import fr.univreunion.bcterm.util.Constants;

/**
 * Abstract interpreter for the path-length domain (DBM representation).
 *
 * Transfer functions (DBM notation: D[x][y] = upper bound on PL(x)-PL(y)):
 *
 *   load i       : assign(s_new, l_i, 0)
 *   store i      : assign(l_i, s_top, 0); projectOut(s_top)
 *   dup          : assign(s_new, s_top, 0)
 *   new C        : assignConst(s_new, 1)
 *   getfield f
 *     primitive  : assignConst(result, 0); projectOut(obj)
 *     cyclic obj : projectOut(obj)  [result unconstrained = ω]
 *     normal     : addUpperBound(result, obj, -1); projectOut(obj)
 *   putfield f   : D[obj][val] ≤ -1 (tighten), alias propagation, projectOut both
 *   const        : assignConst(s_new, 0)
 *   add          : projectOut(op1, op2); assignConst(res, 0)
 *   ifeq/ifne    : projectOut(top)
 *   call         : projectOut each param; push result unconstrained (= ω)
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
            handleGetField((GetFieldInstruction) instruction, state, currentMethodCall);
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
        state.assign(stackVar, localVar, 0);
    }

    private static void handleStore(StoreInstruction instruction, PathLengthState state) {
        String stackVar = state.popFromStack();
        String localVar = "l" + instruction.getIndex();
        state.assign(localVar, stackVar, 0);
        state.projectOut(stackVar);
    }

    private static void handleDup(PathLengthState state) {
        String topVar = state.peekStack();
        String newVar = "s" + state.getStackSize();
        state.pushToStack(newVar);
        state.assign(newVar, topVar, 0);
    }

    private static void handleNew(PathLengthState state) {
        String newVar = "s" + state.getStackSize();
        state.pushToStack(newVar);
        state.assignConst(newVar, 1);
    }

    private static void handleGetField(GetFieldInstruction instruction,
            PathLengthState state, String currentMethodCall) {
        String objVar = state.popFromStack();
        String resultVar = "s" + state.getStackSize();
        state.pushToStack(resultVar);

        if (fr.univreunion.bcterm.analysis.typing.TypeAnalysis.isNonCyclic(instruction.getFieldType())) {
            // NC_τ fields (primitives, String, ...) have no pointer depth
            state.projectOut(objVar);
            state.assignConst(resultVar, 0);
        } else if (isPossiblyCyclic(objVar, currentMethodCall, instruction)) {
            // Cyclic receiver: result is unconstrained (ω)
            state.projectOut(objVar);
        } else {
            // Non-cyclic reference field: PL(result) = PL(obj) - 1
            // When the stack had exactly one element, objVar and resultVar share the same
            // name "s0". Rename obj in the DBM before establishing the offset relationship.
            if (objVar.equals(resultVar)) {
                String objTmp = "__gf_obj__";
                state.rename(objVar, objTmp);
                // One-sided upper bound only: PL(result) ≤ PL(obj)-1 (Definition 37)
                state.addUpperBoundRelative(resultVar, objTmp, -1);
                state.projectOut(objTmp);
            } else {
                state.addUpperBoundRelative(resultVar, objVar, -1);
                state.projectOut(objVar);
            }
        }
    }

    private static void handlePutField(PathLengthState state,
            String currentMethodCall, BytecodeInstruction instruction) {
        String valueVar = state.popFromStack();
        String objVar = state.popFromStack();

        // After o.f = v: PL(o) ≥ PL(v) + 1, i.e. PL(v) - PL(o) ≤ -1
        state.addUpperBoundRelative(valueVar, objVar, -1);

        // Propagate to definite aliases
        for (String alias : getAliasesOf(objVar, currentMethodCall, instruction)) {
            state.addUpperBoundRelative(valueVar, alias, -1);
        }

        state.projectOut(valueVar);
        state.projectOut(objVar);
    }

    private static void handleConst(PathLengthState state) {
        String constVar = "s" + state.getStackSize();
        state.pushToStack(constVar);
        state.assignConst(constVar, 0);
    }

    private static void handleAdd(PathLengthState state) {
        String op2 = state.popFromStack();
        String op1 = state.popFromStack();
        String res = "s" + state.getStackSize();
        state.projectOut(op2);
        state.projectOut(op1);
        state.pushToStack(res);
        state.assignConst(res, 0);
    }

    private static void handleIfEq(PathLengthState state) {
        String top = state.popFromStack();
        state.projectOut(top);
    }

    private static void handleIfNe(PathLengthState state) {
        String top = state.popFromStack();
        state.projectOut(top);
    }

    private static void handleCall(CallInstruction instruction, PathLengthState state) {
        int paramCount = instruction.getParameterCount();
        List<String> poppedVars = new ArrayList<>();
        for (int i = 0; i < paramCount + 1; i++) {
            if (state.isStackEmpty()) break;
            poppedVars.add(state.popFromStack());
        }

        // Always consume to clear stale state even for void calls
        PathLengthState calleeState = PathLengthAnalysisEngine.consumeLastCalleeState();

        if (!instruction.getReturnType().equals("void")) {
            String resultVar = "s" + state.getStackSize();
            state.pushToStack(resultVar);
            if (calleeState != null && !calleeState.isStackEmpty()) {
                String calleeRetVar = calleeState.peekStack();
                // Map callee formals to caller actuals:
                // poppedVars[0] = top of stack = last actual -> callee l(paramCount)
                // poppedVars[1]                             -> callee l(paramCount-1)
                // ...
                // poppedVars[paramCount] = receiver         -> callee l0
                Map<String, String> mapping = new HashMap<>();
                for (int i = 0; i < poppedVars.size(); i++) {
                    mapping.put("l" + (paramCount - i), poppedVars.get(i));
                }
                mapping.put(calleeRetVar, resultVar);
                state.instantiateFrom(calleeState, mapping);
            }
        }

        for (String p : poppedVars) state.projectOut(p);
    }

    // ---- Helpers: consult prior analyses ------------------------------

    private static boolean isPossiblyCyclic(String varName, String methodCallId,
            BytecodeInstruction instruction) {
        Object attached = instruction.getAnalysisResult(Constants.ANALYSIS_RESULT_CYCLIC_VARS);
        if (attached instanceof Set<?>) {
            for (Object item : (Set<?>) attached) {
                if (item instanceof fr.univreunion.bcterm.analysis.cyclicity.CyclicVariable
                        && ((fr.univreunion.bcterm.analysis.cyclicity.CyclicVariable) item)
                                .getVariableName().equals(varName)) {
                    return true;
                }
            }
            return false;
        }

        Map<BytecodeInstruction, CyclicityState> map =
                CyclicityAnalysisEngine.getMethodInstructionStates(methodCallId);
        if (map == null) return false;
        CyclicityState cs = map.get(instruction);
        return cs != null && cs.isPossiblyCyclic(varName);
    }

    private static Set<String> getAliasesOf(String varName, String methodCallId,
            BytecodeInstruction instruction) {
        Object attached = instruction.getAnalysisResult(Constants.ANALYSIS_RESULT_ALIAS_PAIRS);
        if (attached instanceof Set<?>) {
            Set<String> aliases = new HashSet<>();
            for (Object item : (Set<?>) attached) {
                if (item instanceof fr.univreunion.bcterm.analysis.aliasing.AliasPair) {
                    fr.univreunion.bcterm.analysis.aliasing.AliasPair pair =
                            (fr.univreunion.bcterm.analysis.aliasing.AliasPair) item;
                    if (pair.getVar1().equals(varName)) {
                        aliases.add(pair.getVar2());
                    } else if (pair.getVar2().equals(varName)) {
                        aliases.add(pair.getVar1());
                    }
                }
            }
            return aliases;
        }

        Map<BytecodeInstruction, AliasingState> map =
                AliasingAnalysisEngine.getMethodInstructionStates(methodCallId);
        if (map == null) return new HashSet<>();
        AliasingState as = map.get(instruction);
        return as != null ? as.getAliasesOf(varName) : new HashSet<>();
    }
}
