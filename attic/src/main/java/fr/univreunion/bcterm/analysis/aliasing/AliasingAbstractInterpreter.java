package fr.univreunion.bcterm.analysis.aliasing;

import java.util.HashSet;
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
 * Analyzer for tracking and managing alias relationships between variables
 * during bytecode analysis.
 * 
 * This class provides static methods to track aliasing states across method
 * calls,
 * analyze bytecode instructions for potential alias changes, and query alias
 * relationships.
 * 
 * The analyzer maintains a mapping of method calls to their current aliasing
 * states,
 * allowing for precise tracking of variable aliases during bytecode
 * interpretation.
 */
public class AliasingAbstractInterpreter {

    public static String formatForLabel(Set<AliasPair> aliasPairs) {
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        boolean first = true;
        for (AliasPair pair : aliasPairs) {
            if (!first) {
                sb.append(",");
            }
            sb.append(pair.toString());
            first = false;
        }
        sb.append("}");
        return sb.toString();
    }

    public static AliasingState execute(BytecodeInstruction instruction, AliasingState state,
            String currentMethodCall) {
        if (instruction instanceof LoadInstruction) {
            handleLoadInstruction((LoadInstruction) instruction, state);
        } else if (instruction instanceof StoreInstruction) {
            handleStoreInstruction((StoreInstruction) instruction, state);
        } else if (instruction instanceof GetFieldInstruction) {
            handleGetFieldInstruction((GetFieldInstruction) instruction, state);
        } else if (instruction instanceof PutFieldInstruction) {
            handlePutFieldInstruction((PutFieldInstruction) instruction, state);
        } else if (instruction instanceof NewInstruction) {
            handleNewInstruction((NewInstruction) instruction, state);
        } else if (instruction instanceof ConstInstruction) {
            handleConstInstruction((ConstInstruction) instruction, state);
        } else if (instruction instanceof CallInstruction) {
            handleCallInstruction((CallInstruction) instruction, state);
        } else if (instruction instanceof DupInstruction) {
            handleDupInstruction((DupInstruction) instruction, state);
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

    private static void handleStoreInstruction(StoreInstruction instruction, AliasingState state) {
        int localIndex = instruction.getIndex();
        String localVar = "l" + localIndex;
        String stackVar = state.popFromStack();

        // l_i is being overwritten: every pair where it appears bare or as an
        // expression root refers to the OLD value, so drop them before we collect
        // s_n's aliases (otherwise we'd carry stale expressions like l_i.next).
        state.removeAliasesInvolvingRoot(localVar);

        Set<String> stackAliases = state.getAliasesOf(stackVar);
        String stackPrefix = stackVar + ".";
        for (String alias : stackAliases) {
            // Skip aliases rooted at the popped slot: (s_n, s_n.f) would become
            // (l_i, l_i.f), a spurious self-cyclicity claim. The receiver/field
            // relationship of the OLD s_n has no clean post-state representation.
            if (alias.equals(stackVar) || alias.startsWith(stackPrefix)) {
                continue;
            }
            state.addAliasPair(localVar, alias);
        }

        // Clear the popped slot entirely (bare and as expression root).
        state.removeAliasesInvolvingRoot(stackVar);
    }

    private static void handleDupInstruction(DupInstruction instruction, AliasingState state) {
        String topVar = state.peekStack();
        String newStackVar = "s" + state.getStackSize();
        state.pushToStack(newStackVar);
        state.addAliasPair(topVar, newStackVar);
    }

    private static void handleLoadInstruction(LoadInstruction instruction, AliasingState state) {
        int localIndex = instruction.getIndex();
        String localVar = "l" + localIndex;
        String stackVar = "s" + state.getStackSize();

        state.pushToStack(stackVar);
        state.addAliasPair(localVar, stackVar);
    }

    private static void handleGetFieldInstruction(GetFieldInstruction instruction, AliasingState state) {
        String objectVar = state.popFromStack();
        // objectVar == "s" + state.getStackSize() (same stack slot, always)
        String resultVar = "s" + state.getStackSize();

        // Collect the receiver's bare aliases BEFORE the slot is reused.
        // We deliberately do NOT include objectVar itself: the slot string is
        // reused for resultVar, so (resultVar, objectVar.f) would degenerate to
        // (s_n, s_n.f) — a self-cyclicity claim that holds only when the
        // receiver actually is cyclic at field f, which we cannot assume here.
        Set<String> receiverAliases = new HashSet<>(state.getAliasesOf(objectVar));

        state.pushToStack(resultVar);

        // Clear stale references to this stack slot (objectVar == resultVar) —
        // bare and as expression root.
        state.removeAliasesInvolvingRoot(resultVar);

        // Paper Figure 4 (Nikolić & Spoto ICTAC 2012): A_res = { v.f | v ∈ A_receiver ∩ Var }
        String fieldName = instruction.getFieldName();
        for (String v : receiverAliases) {
            if (!v.contains(".")) { // only simple variable names, not field expressions
                state.addAliasPair(resultVar, v + "." + fieldName);
            }
        }
    }

    private static void handlePutFieldInstruction(PutFieldInstruction instruction, AliasingState state) {
        String valueVar = state.popFromStack();
        String objectVar = state.popFromStack();

        // Invalidate expression aliases of the form "*.fieldName" — they're stale after this write
        // (paper: expressions canBeAffected by the putfield; simple variable aliases are unaffected)
        state.removeExpressionAliasesForField(instruction.getFieldName());

        // Remove consumed stack slots (bare and as expression root) — the values
        // are gone from the stack and "s_n.f" can no longer be evaluated.
        state.removeAliasesInvolvingRoot(objectVar);
        state.removeAliasesInvolvingRoot(valueVar);
    }

    private static void handleNewInstruction(NewInstruction instruction, AliasingState state) {
        String newObjectVar = "s" + state.getStackSize();

        state.pushToStack(newObjectVar);
    }

    private static void handleConstInstruction(ConstInstruction instruction, AliasingState state) {
        String constVar = "s" + state.getStackSize();

        state.pushToStack(constVar);
    }

    private static void handleCallInstruction(CallInstruction instruction, AliasingState state) {
        int paramCount = instruction.getParameterCount();
        java.util.List<String> poppedVars = new java.util.ArrayList<>();
        for (int i = 0; i < paramCount + 1; i++) {
            poppedVars.add(state.popFromStack());
        }
        // Figure 5 rule #18 (Nikolić & Spoto ICTAC 2012): only remove expression aliases x.f
        // where x canBeAffected — i.e., x aliases with one of the actual parameters.
        // Expression aliases of locals not reachable through any actual are preserved.
        java.util.Set<String> affectedRoots = new java.util.HashSet<>();
        for (String actual : poppedVars) {
            if (!actual.contains(".")) affectedRoots.add(actual);
            for (String alias : state.getAliasesOf(actual)) {
                if (!alias.contains(".")) affectedRoots.add(alias);
            }
        }
        state.removeExpressionAliasesWithRootIn(affectedRoots);
        // Remove consumed stack slots (bare and as expression root).
        for (String paramVar : poppedVars) {
            state.removeAliasesInvolvingRoot(paramVar);
        }
        if (!instruction.getReturnType().equals("void")) {
            String resultVar = "s" + state.getStackSize();
            state.pushToStack(resultVar);
        }
    }

    private static void handleAddInstruction(AddInstruction instruction, AliasingState state) {
        String op2 = state.popFromStack();
        String op1 = state.popFromStack();

        String resultVar = "s" + state.getStackSize();
        state.pushToStack(resultVar);

        state.removeAliasesInvolvingRoot(op1);
        state.removeAliasesInvolvingRoot(op2);
    }

    private static void handleIfEqOfTypeInstruction(IfEqOfTypeInstruction instruction, AliasingState state) {
        String topVar = state.popFromStack();

        state.removeAliasesInvolvingRoot(topVar);
    }

    private static void handleIfNeOfTypeInstruction(IfNeOfTypeInstruction instruction, AliasingState state) {
        String topVar = state.popFromStack();

        state.removeAliasesInvolvingRoot(topVar);
    }

    private static void handleIfCmpInstruction(AliasingState state) {
        String v2 = state.popFromStack();
        String v1 = state.popFromStack();
        state.removeAliasesInvolvingRoot(v2);
        state.removeAliasesInvolvingRoot(v1);
    }
}
