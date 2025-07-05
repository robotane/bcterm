package fr.univreunion.bcterm.analysis.pathlength;

import java.util.HashMap;
import java.util.Map;

import fr.univreunion.bcterm.analysis.AbstractAnalysisEngine;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.util.Constants;
import fr.univreunion.bcterm.util.Logger;

/**
 * Analysis engine for the path-length abstract domain.
 *
 * Must be run AFTER the aliasing, sharing, and cyclicity analyses, because
 * it reads their results (via static maps) during the transfer function for
 * putfield and getfield.
 *
 * The fixpoint criterion is: the path-length map no longer grows (component-
 * wise max / LUB). Because the domain is finite and values can only increase,
 * convergence is guaranteed.
 */
public class PathLengthAnalysisEngine implements AbstractAnalysisEngine {

    private static final java.util.logging.Logger logger =
            Logger.getLogger(PathLengthAnalysisEngine.class);

    // Static state shared across instances (like the other engines)
    private static final Map<String, Map<BytecodeInstruction, PathLengthState>> methodInstructionStates =
            new HashMap<>();
    private static final Map<String, PathLengthState>  methodStates        = new HashMap<>();
    private static final Map<String, Integer>           methodCallCounters  = new HashMap<>();

    private String currentMethodCall = null;
    private PathLengthState currentState = null;
    private static Map<BytecodeInstruction, PathLengthState> currentInstructionState = new HashMap<>();

    // ---- AbstractAnalysisEngine interface ----------------------------

    @Override
    public boolean analyze(BytecodeInstruction instruction) {
        PathLengthState stateBefore = getCurrentState().copy();
        PathLengthAbstractInterpreter.execute(instruction, currentState, currentMethodCall);

        if (currentInstructionState.containsKey(instruction)) {
            PathLengthState oldState = currentInstructionState.get(instruction);
            PathLengthState lub = oldState.union(stateBefore);

            if (lub.getPathLengths().equals(oldState.getPathLengths())) {
                return false;  // fixpoint reached
            }

            currentInstructionState.put(instruction, lub);
            return true;
        }

        currentInstructionState.put(instruction, stateBefore);
        return true;
    }

    @Override
    public void setCurrentMethodCall(String methodCallId) {
        this.currentMethodCall = methodCallId;
        methodInstructionStates.putIfAbsent(methodCallId, new HashMap<>());
        methodStates.putIfAbsent(methodCallId, new PathLengthState());
        PathLengthAnalysisEngine.currentInstructionState = methodInstructionStates.get(methodCallId);
        currentState = methodStates.get(methodCallId);
    }

    @Override
    public PathLengthState getCurrentState() {
        return currentState == null ? new PathLengthState() : currentState;
    }

    @Override
    public void reset() {
        methodInstructionStates.clear();
        methodStates.clear();
        currentInstructionState = new HashMap<>();
        currentMethodCall = null;
        currentState = null;
    }

    @Override
    public String getName() {
        return "Path-Length Analysis";
    }

    @Override
    public Object getCurrentAnalysisResults() {
        return getCurrentState().getPathLengths();
    }

    @Override
    public String generateMethodCallId(String methodName) {
        int count = methodCallCounters.getOrDefault(methodName, 0) + 1;
        methodCallCounters.put(methodName, count);
        return methodName + "_call" + count;
    }

    @Override
    public void addAnalysisResultToInstruction(BytecodeInstruction instruction, Object result) {
        instruction.addAnalysisResult(Constants.ANALYSIS_RESULT_PATH_LENGTH, result);
    }

    @Override
    public Map<String, Map<BytecodeInstruction, PathLengthState>> getMethodInstructionStates() {
        return methodInstructionStates;
    }

    @Override
    public Map<BytecodeInstruction, PathLengthState> getCurrentInstructionState() {
        return currentInstructionState;
    }

    // ---- Static accessor (used by downstream analyses) ---------------

    public static Map<BytecodeInstruction, PathLengthState> getMethodInstructionStates(String methodCallId) {
        return methodInstructionStates.get(methodCallId);
    }
}
