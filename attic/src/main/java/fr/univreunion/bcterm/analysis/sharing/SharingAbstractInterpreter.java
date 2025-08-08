package fr.univreunion.bcterm.analysis.sharing;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

/**
 * Analyzer for tracking and managing sharing relationships between variables
 * during bytecode analysis.
 * 
 * This class provides static methods to track sharing states across method
 * calls,
 * analyze bytecode instructions for potential sharing changes, and query
 * sharing
 * relationships.
 * 
 * Case 1 (No sharing):
 * When two variables point to completely disjoint data structures,
 * they do not share any memory locations.
 *
 * Case 2 (Sharing):
 * When one variable can reach memory locations reachable by another variable
 * (e.g., through field references like sh2 == sh1.next), they share memory.
 * 
 * This implementation is based on the pair-sharing analysis approach described
 * in:
 * "Pair-Sharing Analysis of Object-Oriented Programs" by Stefano Secci and
 * Fausto Spoto,
 * which formalizes the abstract domain for pair-sharing and provides a
 * compositional
 * abstract semantics for static analysis.
 */
public class SharingAbstractInterpreter {

    public static String formatForLabel(Set<SharingPair> sharingPairs) {
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        boolean first = true;
        for (SharingPair pair : sharingPairs) {
            if (!first) {
                sb.append(",");
            }
            sb.append(pair.toString());
            first = false;
        }
        sb.append("}");
        return sb.toString();
    }

    public static SharingState execute(BytecodeInstruction instruction, SharingState state, String currentMethodCall) {
        if (instruction instanceof LoadInstruction) {
            handleLoadInstruction((LoadInstruction) instruction, state);
        } else if (instruction instanceof StoreInstruction) {
            handleStoreInstruction((StoreInstruction) instruction, state, currentMethodCall);
        } else if (instruction instanceof GetFieldInstruction) {
            handleGetFieldInstruction((GetFieldInstruction) instruction, state);
        } else if (instruction instanceof PutFieldInstruction) {
            handlePutFieldInstruction((PutFieldInstruction) instruction, state, currentMethodCall);
        } else if (instruction instanceof NewInstruction) {
            handleNewInstruction((NewInstruction) instruction, state);
        } else if (instruction instanceof ConstInstruction) {
            handleConstInstruction((ConstInstruction) instruction, state);
        } else if (instruction instanceof CallInstruction) {
            handleCallInstruction((CallInstruction) instruction, state);
        } else if (instruction instanceof DupInstruction) {
            handleDupInstruction((DupInstruction) instruction, state, currentMethodCall);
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

    private static void handleLoadInstruction(LoadInstruction instruction, SharingState state) {
        int localIndex = instruction.getIndex();
        String localVar = "l" + localIndex;
        String stackVar = "s" + state.getStackSize();

        state.pushToStack(stackVar);
        state.addSharingPair(localVar, stackVar);
        // Propagate non-null marker (paper SE[load i]: (s,s) if (l_i,l_i) ∈ sh)
        if (state.hasSelfPair(localVar)) {
            state.addSharingPair(stackVar, stackVar);
        }
        // Paper Section 5.2: use sh*_{l_i, s} (one-step star closure), not full TC
        state.starClosureWrtV(new HashSet<>(Arrays.asList(localVar, stackVar)));
    }

    private static void handleStoreInstruction(StoreInstruction instruction, SharingState state,
            String currentMethodCall) {
        int localIndex = instruction.getIndex();
        String localVar = "l" + localIndex;
        String stackVar = state.popFromStack();
        Set<String> stackSharing = state.getSharingVarsWith(stackVar);
        boolean stackHasSelfPair = state.hasSelfPair(stackVar);

        state.removeSharingPairsFor(localVar);

        for (String shared : stackSharing) {
            state.addSharingPair(localVar, shared);
        }
        if (stackHasSelfPair) {
            state.addSharingPair(localVar, localVar);
        }
        state.computeTransitiveClosure();

        state.removeSharingPairsFor(stackVar);
    }

    private static void handleGetFieldInstruction(GetFieldInstruction instruction, SharingState state) {
        String objectVar = state.popFromStack();
        String resultVar = "s" + state.getStackSize();

        state.pushToStack(resultVar);

        state.addSharingPair(objectVar, resultVar);
        // Paper Section 5.2 SE^I[v.f]: use sh*_{obj, s} (one-step star closure), not full TC
        state.starClosureWrtV(new HashSet<>(Arrays.asList(objectVar, resultVar)));
    }

    private static void handlePutFieldInstruction(PutFieldInstruction instruction, SharingState state,
            String currentMethodCall) {
        String valueVar = state.popFromStack();
        String objectVar = state.popFromStack();
        Set<String> objectRelated = new HashSet<>(state.getSharingVarsWith(objectVar));
        Set<String> valueRelated = new HashSet<>(state.getSharingVarsWith(valueVar));

        objectRelated.add(objectVar);
        valueRelated.add(valueVar);

        for (String objectAliasOrSharer : objectRelated) {
            for (String valueAliasOrSharer : valueRelated) {
                state.addSharingPair(objectAliasOrSharer, valueAliasOrSharer);
            }
        }
        state.computeTransitiveClosure();

        state.removeSharingPairsFor(valueVar);
        state.removeSharingPairsFor(objectVar);
    }

    private static void handleNewInstruction(NewInstruction instruction, SharingState state) {
        String newObjectVar = "s" + state.getStackSize();
        state.pushToStack(newObjectVar);
        // new always returns a non-null fresh object (paper SE[new κ]: add (s,s))
        state.addSharingPair(newObjectVar, newObjectVar);
    }

    private static void handleConstInstruction(ConstInstruction instruction, SharingState state) {
        String constVar = "s" + state.getStackSize();
        state.pushToStack(constVar);
    }

    private static void handleCallInstruction(CallInstruction instruction, SharingState state) {
        int paramCount = instruction.getParameterCount();
        List<String> actuals = new ArrayList<>();
        for (int i = 0; i < paramCount + 1; i++) {
            actuals.add(state.popFromStack());
        }

        // Collect caller locals (non-stack vars) sharing with any actual
        Set<String> localSet = new HashSet<>();
        for (String actual : actuals) {
            for (String sharedVar : state.getSharingVarsWith(actual)) {
                if (!sharedVar.startsWith("s")) {
                    localSet.add(sharedVar);
                }
            }
        }

        // Remove actual stack-slot pairs
        for (String actual : actuals) {
            state.removeSharingPairsFor(actual);
        }

        String resultVar = null;
        if (!instruction.getReturnType().equals("void")) {
            resultVar = "s" + state.getStackSize();
            state.pushToStack(resultVar);
            // Conservatively: result may share with all locals that shared with params
            for (String local : localSet) {
                state.addSharingPair(resultVar, local);
            }
        }

        // Star-close w.r.t. localSet ∪ {resultVar} (paper Section 5.3 no-summary approximation)
        Set<String> closureVars = new HashSet<>(localSet);
        if (resultVar != null) closureVars.add(resultVar);
        if (!closureVars.isEmpty()) {
            state.starClosureWrtV(closureVars);
        }
    }

    private static void handleDupInstruction(DupInstruction instruction, SharingState state, String currentMethodCall) {
        String topVar = state.peekStack();
        String newStackVar = "s" + state.getStackSize();
        state.pushToStack(newStackVar);
        state.addSharingPair(topVar, newStackVar);
        state.computeTransitiveClosure();
    }

    private static void handleAddInstruction(AddInstruction instruction, SharingState state) {
        String op2 = state.popFromStack();
        String op1 = state.popFromStack();
        String resultVar = "s" + state.getStackSize();

        state.pushToStack(resultVar);

        state.removeSharingPairsFor(op1);
        state.removeSharingPairsFor(op2);
    }

    private static void handleIfEqOfTypeInstruction(IfEqOfTypeInstruction instruction, SharingState state) {
        String topVar = state.popFromStack();
        state.removeSharingPairsFor(topVar);
    }

    private static void handleIfNeOfTypeInstruction(IfNeOfTypeInstruction instruction, SharingState state) {
        String topVar = state.popFromStack();
        state.removeSharingPairsFor(topVar);
    }

    private static void handleIfCmpInstruction(SharingState state) {
        String v2 = state.popFromStack();
        String v1 = state.popFromStack();
        state.removeSharingPairsFor(v2);
        state.removeSharingPairsFor(v1);
    }
}
