package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.List;

/**
 * Common JVM frame view exposed by abstract states used by the CFG worklist
 * engine.
 */
public interface StackFrameState {
    List<String> getStackVariables();

    int getStackSize();

    String popFromStack();

    void pushToStack(String variable);
}
