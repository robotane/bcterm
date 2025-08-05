package fr.univreunion.bcterm.analysis.cyclicity;

import java.util.Set;

import fr.univreunion.bcterm.analysis.sharing.SharingAnalysisEngine;
import fr.univreunion.bcterm.analysis.sharing.SharingState;
import fr.univreunion.bcterm.analysis.typing.TypeAnalysis;

import fr.univreunion.bcterm.jvm.instruction.AddInstruction;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.ConstInstruction;
import fr.univreunion.bcterm.jvm.instruction.DupInstruction;
import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfCmpInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.jvm.instruction.NewInstruction;
import fr.univreunion.bcterm.jvm.instruction.PutFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.StoreInstruction;
import fr.univreunion.bcterm.util.Constants;

/**
 * Analyzer for tracking and managing cyclicity relationships between variables
 * during bytecode analysis.
 * 
 * This class provides static methods to track cyclicity states across method
 * calls,
 * analyze bytecode instructions for potential cyclicity changes, and query
 * cyclicity
 * relationships.
 * 
 * The analyzer maintains a mapping of method calls to their current cyclicity
 * states,
 * allowing for precise tracking of variable cyclicity during bytecode
 * interpretation.
 */
public class CyclicityAbstractInterpreter {

    public static String formatForLabel(Set<CyclicVariable> cyclicVariables) {
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        boolean first = true;
        for (CyclicVariable cyclicVar : cyclicVariables) {
            if (!first) {
                sb.append(",");
            }
            sb.append(cyclicVar.getVariableName());
            first = false;
        }
        sb.append("}");
        return sb.toString();
    }

    public static CyclicityState execute(BytecodeInstruction instruction, CyclicityState state,
            String currentMethodCall) {
        if (instruction instanceof LoadInstruction) {
            handleLoadInstruction((LoadInstruction) instruction, state);
        } else if (instruction instanceof StoreInstruction) {
            handleStoreInstruction((StoreInstruction) instruction, state);
        } else if (instruction instanceof DupInstruction) {
            handleDupInstruction((DupInstruction) instruction, state);
        } else if (instruction instanceof NewInstruction) {
            handleNewInstruction((NewInstruction) instruction, state);
        } else if (instruction instanceof PutFieldInstruction) {
            handlePutFieldInstruction((PutFieldInstruction) instruction, state, currentMethodCall);
        } else if (instruction instanceof CallInstruction) {
            handleCallInstruction((CallInstruction) instruction, state, currentMethodCall);
        } else if (instruction instanceof GetFieldInstruction) {
            handleGetFieldInstruction((GetFieldInstruction) instruction, state);
        } else if (instruction instanceof ConstInstruction) {
            handleConstInstruction((ConstInstruction) instruction, state);
        } else if (instruction instanceof AddInstruction) {
            handleAddInstruction((AddInstruction) instruction, state);
        } else if (instruction instanceof IfEqOfTypeInstruction) {
            handleIfEqOfTypeInstruction((IfEqOfTypeInstruction) instruction, state);
        } else if (instruction instanceof IfNeOfTypeInstruction) {
            handleIfNeOfTypeInstruction((IfNeOfTypeInstruction) instruction, state);
        } else if (instruction instanceof IfCmpInstruction) {
            handleIfCmpInstruction(state);
        }

        return state;
    }

    private static void handleLoadInstruction(LoadInstruction instruction, CyclicityState state) {
        int localIndex = instruction.getIndex();
        String localVar = "l" + localIndex;
        String stackVar = "s" + state.getStackSize();

        state.pushToStack(stackVar);

        if (state.isPossiblyCyclic(localVar)) {
            state.addPossiblyCyclic(stackVar);
        }
    }

    private static void handleStoreInstruction(StoreInstruction instruction, CyclicityState state) {
        int localIndex = instruction.getIndex();
        String localVar = "l" + localIndex;
        String stackVar = state.popFromStack();

        state.removePossiblyCyclic(localVar);
        if (state.isPossiblyCyclic(stackVar)) {
            state.addPossiblyCyclic(localVar);
        }
        state.removePossiblyCyclic(stackVar);
    }

    private static void handleDupInstruction(DupInstruction instruction, CyclicityState state) {
        String topVar = state.peekStack();
        String newStackVar = "s" + state.getStackSize();

        state.pushToStack(newStackVar);

        if (state.isPossiblyCyclic(topVar)) {
            state.addPossiblyCyclic(newStackVar);
        }
    }

    private static void handleNewInstruction(NewInstruction instruction, CyclicityState state) {
        String newObjectVar = "s" + state.getStackSize();
        state.pushToStack(newObjectVar);
    }

    private static void handlePutFieldInstruction(PutFieldInstruction instruction, CyclicityState state,
            String currentMethodCall) {
        String valueVar = state.popFromStack();
        String objectVar = state.popFromStack();


        SharingState sharingState = sharingStateAt(instruction, currentMethodCall);

        boolean valueIsCyclic = state.isPossiblyCyclic(valueVar);
        boolean objectAndValueShare = sharingState != null && sharingState.mayShare(objectVar, valueVar);

        if (valueIsCyclic || objectAndValueShare) {
            if (sharingState != null) {
                Set<String> variablesSharingWithObject = sharingState.getSharingVarsWith(objectVar);
                for (String var : variablesSharingWithObject) {
                    state.addPossiblyCyclic(var);
                }
            }
        }

        state.removePossiblyCyclic(valueVar);
        state.removePossiblyCyclic(objectVar);
    }

    private static void handleCallInstruction(CallInstruction instruction, CyclicityState state,
            String currentMethodCall) {
        int paramCount = instruction.getParameterCount();
        java.util.List<String> params = new java.util.ArrayList<>();

        for (int i = 0; i < paramCount + 1; i++) {
            if (state.isStackEmpty())
                break;
            params.add(state.popFromStack());
        }

        SharingState sharingState = sharingStateAt(instruction, currentMethodCall);

        // Paper Figure 4 NCE[v.m(v_1,...,v_n)](nc): SE = vars sharing with any actual, minus NC_τ.
        // SE must be removed from nc (added to possibly-cyclic) UNCONDITIONALLY — a call can
        // introduce cycles even when all params are currently non-cyclic (e.g. closing a list).
        if (sharingState != null) {
            Set<String> allSharingVariables = new java.util.HashSet<>();
            for (String paramVar : params) {
                allSharingVariables.addAll(sharingState.getSharingVarsWith(paramVar));
            }
            // NC_τ filter (Definition 9, Rossignoli & Spoto VMCAI 2006): skip variables whose
            // declared type is provably non-cyclic (primitives, String).
            for (String var : allSharingVariables) {
                if (!TypeAnalysis.isNonCyclic(state.getLocalType(var))) {
                    state.addPossiblyCyclic(var);
                }
            }
        }

        for (String paramVar : params) {
            state.removePossiblyCyclic(paramVar);
        }

        if (!instruction.getReturnType().equals("void")) {
            String resultVar = "s" + state.getStackSize();
            state.pushToStack(resultVar);
            // A non-void return from an unknown callee is conservatively cyclic
            state.addPossiblyCyclic(resultVar);
        }
    }

    private static void handleGetFieldInstruction(GetFieldInstruction instruction, CyclicityState state) {
        String objectVar = state.popFromStack();
        // Capture before state modification: objectVar and resultVar reuse the same slot name.
        boolean objectIsCyclic = state.isPossiblyCyclic(objectVar);

        String resultVar = "s" + state.getStackSize();
        state.pushToStack(resultVar);
        state.removePossiblyCyclic(resultVar);

        // NC_τ (Definition 9, Rossignoli & Spoto VMCAI 2006): if the field's declared type is
        // provably non-cyclic (primitives, String, ...), the result cannot form a cyclic structure.
        if (!TypeAnalysis.isNonCyclic(instruction.getFieldType()) && objectIsCyclic) {
            state.addPossiblyCyclic(resultVar);
        }
    }

    private static void handleConstInstruction(ConstInstruction instruction, CyclicityState state) {
        String constVar = "s" + state.getStackSize();
        state.pushToStack(constVar);
    }

    private static void handleAddInstruction(AddInstruction instruction, CyclicityState state) {
        String op2 = state.popFromStack();
        String op1 = state.popFromStack();
        String resultVar = "s" + state.getStackSize();

        state.pushToStack(resultVar);

        state.removePossiblyCyclic(op1);
        state.removePossiblyCyclic(op2);
    }

    private static void handleIfEqOfTypeInstruction(IfEqOfTypeInstruction instruction, CyclicityState state) {
        String topVar = state.popFromStack();
        // null-branch: popped var is null → definitely non-cyclic (removePossiblyCyclic is correct)
        // TODO GAP 5: for v==w (non-null equality), both v and w are mutual aliases — if one is
        // non-cyclic the other is too. Requires edge-sensitive branch context plumbing.
        state.removePossiblyCyclic(topVar);
    }

    private static void handleIfNeOfTypeInstruction(IfNeOfTypeInstruction instruction, CyclicityState state) {
        String topVar = state.popFromStack();
        state.removePossiblyCyclic(topVar);
    }

    private static void handleIfCmpInstruction(CyclicityState state) {
        String v2 = state.popFromStack();
        String v1 = state.popFromStack();
        state.removePossiblyCyclic(v2);
        state.removePossiblyCyclic(v1);
    }

    @SuppressWarnings("unchecked")
    private static SharingState sharingStateAt(BytecodeInstruction instruction, String currentMethodCall) {
        Object attached = instruction.getAnalysisResult(Constants.ANALYSIS_RESULT_SHARING_PAIRS);
        if (attached instanceof Set<?>) {
            SharingState state = new SharingState();
            for (Object item : (Set<Object>) attached) {
                if (item instanceof fr.univreunion.bcterm.analysis.sharing.SharingPair) {
                    fr.univreunion.bcterm.analysis.sharing.SharingPair pair =
                            (fr.univreunion.bcterm.analysis.sharing.SharingPair) item;
                    state.addSharingPair(pair.getVar1(), pair.getVar2());
                }
            }
            state.computeTransitiveClosure();
            return state;
        }

        java.util.Map<BytecodeInstruction, SharingState> sharingStates =
                SharingAnalysisEngine.getMethodInstructionStates(currentMethodCall);
        return sharingStates == null ? null : sharingStates.get(instruction);
    }
}
