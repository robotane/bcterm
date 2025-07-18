package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import fr.univreunion.bcterm.jvm.instruction.CallInstruction;

/**
 * Stack/formal mapping for a bytecode virtual call.
 *
 * The operand stack stores actuals bottom-to-top as receiver, arg1, ..., argN.
 * The callee frame stores them as l0, l1, ..., lN.
 */
public final class CallSite {
    private final CallInstruction instruction;

    public CallSite(CallInstruction instruction) {
        this.instruction = instruction;
    }

    public int actualCount() {
        return instruction.getParameterCount() + 1;
    }

    public List<String> actualsBottomToTop(List<String> stackVariables) {
        int actualCount = actualCount();
        if (stackVariables.size() < actualCount) {
            throw new IllegalStateException("Stack underflow before " + instruction);
        }
        return new ArrayList<>(stackVariables.subList(stackVariables.size() - actualCount, stackVariables.size()));
    }

    public Map<String, String> formalToActualMap(List<String> stackVariables) {
        List<String> actuals = actualsBottomToTop(stackVariables);
        Map<String, String> mapping = new LinkedHashMap<>();
        for (int i = 0; i < actuals.size(); i++) {
            mapping.put("l" + i, actuals.get(i));
        }
        return mapping;
    }
}
