package fr.univreunion.bcterm.clp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.AliasPair;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicVariable;
import fr.univreunion.bcterm.analysis.pathlength.relation.PathLengthRelation;
import fr.univreunion.bcterm.analysis.pathlength.relation.PlConstraint;
import fr.univreunion.bcterm.analysis.pathlength.relation.PlLinearExpression;
import fr.univreunion.bcterm.analysis.sharing.SharingPair;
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
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Constants;

/**
 * Builds CLP(PL) clauses that follow the relational interprocedural
 * construction: block summaries are predicates over inputs and method outputs,
 * and calls are encoded as call-setup constraints + callee summary predicate +
 * caller continuation.
 */
final class ClpPlRelationBuilder {
    private final Program program;
    private final Map<Method, MethodShape> shapes = new LinkedHashMap<>();
    private final Map<Method, MethodInterface> interfaces = new LinkedHashMap<>();
    private final Map<Method, List<ClpPlClause>> cachedClauses = new LinkedHashMap<>();
    private final Set<String> emittedHelperPredicates = new LinkedHashSet<>();

    ClpPlRelationBuilder(Program program) {
        this.program = program;
        for (Method method : program.getMethods().values()) {
            MethodShape shape = computeShape(method);
            shapes.put(method, shape);
            interfaces.put(method, computeInterface(method, shape));
        }
    }

    List<ClpPlClause> clausesFor(Method method) {
        List<ClpPlClause> cached = cachedClauses.get(method);
        if (cached != null) {
            return cached;
        }

        List<ClpPlClause> clauses = new ArrayList<>();
        MethodInterface methodInterface = interfaces.get(method);
        Frame startFrame = shapes.get(method).entryFrames.get(method.getStartBlock());
        List<String> methodHeadArguments = new ArrayList<>(entryVariables(startFrame));
        methodHeadArguments.addAll(methodInterface.outputVariables);
        clauses.add(new ClpPlClause(methodPredicate(method), methodHeadArguments,
                Collections.emptyList(),
                Collections.singletonList(new ClpPlClause.Atom(predicate(method, method.getStartBlock()),
                        methodHeadArguments))));
        for (BasicBlock block : method.getCfg().getBlocks()) {
            Frame entryFrame = shapes.get(method).entryFrames.get(block);
            if (entryFrame == null) {
                continue;
            }
            clauses.addAll(emitBlock(method, block, entryFrame));
        }
        cachedClauses.put(method, clauses);
        return clauses;
    }

    static String predicate(Method method, BasicBlock block) {
        return "b_" + sanitize(method.getName()) + "_" + block.getId();
    }

    private List<ClpPlClause> emitBlock(Method method, BasicBlock block, Frame entryFrame) {
        List<ClpPlClause> clauses = new ArrayList<>();
        MethodInterface methodInterface = interfaces.get(method);
        String predicate = predicate(method, block);
        List<String> headArguments = new ArrayList<>(entryVariables(entryFrame));
        headArguments.addAll(methodInterface.outputVariables);
        List<BasicBlock> successors = orderedSuccessors(method, block);
        Translation blockEntryTranslation = new Translation(entryFrame);
        if (successors.size() > 1) {
            for (BasicBlock successor : successors) {
                emitSequence(clauses, predicate, headArguments, method, block, block.getInstructions(),
                        blockEntryTranslation, methodInterface.outputVariables,
                        Continuation.edge(successor, ContinuationKind.BRANCH));
            }
        } else {
            emitSequence(clauses, predicate, headArguments, method, block, block.getInstructions(),
                    blockEntryTranslation, methodInterface.outputVariables, continuation(method, block));
        }
        return clauses;
    }

    private void emitSequence(List<ClpPlClause> clauses, String predicate, List<String> headArguments,
            Method method, BasicBlock block, List<BytecodeInstruction> instructions, Translation entryTranslation,
            List<String> methodOutputs, Continuation continuation) {
        int callIndex = firstCallIndex(instructions);
        if (callIndex < 0) {
            emitNoCallClause(clauses, predicate, headArguments, method, block, instructions, entryTranslation,
                    methodOutputs, continuation);
            return;
        }

        Translation prefix = translateFrom(instructions.subList(0, callIndex), entryTranslation);
        CallInstruction call = (CallInstruction) instructions.get(callIndex);
        Method callee = program.getMethod(call.getMethodName());
        if (callee == null) {
            throw new IllegalStateException("Cannot export CLP(PL) call to unknown method: " + call.getMethodName());
        }

        MethodInterface calleeInterface = interfaces.get(callee);
        int actualCount = call.getParameterCount() + 1;
        requireStack(prefix, actualCount, call);

        List<String> calleeInputs = new ArrayList<>();
        for (int i = actualCount; i >= 1; i--) {
            calleeInputs.add(prefix.stack.get(prefix.stack.size() - i).variable);
        }

        Translation afterCall = prefix.copy();
        List<String> calleeOutputs = freshVariables(afterCall, calleeInterface.outputVariables.size());
        applyCallReturn(afterCall, call, calleeOutputs);

        String continuationPredicate = helperPredicate(predicate, callIndex + 1, continuation);
        List<String> continuationArguments = new ArrayList<>(afterCall.outputVariables());
        continuationArguments.addAll(methodOutputs);

        List<ClpPlClause.Atom> bodyAtoms = new ArrayList<>();
        bodyAtoms.add(new ClpPlClause.Atom(methodPredicate(callee),
                concat(calleeInputs, calleeOutputs)));
        bodyAtoms.add(new ClpPlClause.Atom(continuationPredicate, continuationArguments));

        clauses.add(new ClpPlClause(predicate, headArguments,
                constraintsToStrings(afterCall.constraints), bodyAtoms));

        String helperKey = continuationPredicate + "/" + continuationArguments.size();
        if (emittedHelperPredicates.add(helperKey)) {
            emitSequence(clauses, continuationPredicate, continuationArguments, method, block,
                    instructions.subList(callIndex + 1, instructions.size()), afterCall, methodOutputs,
                    continuation);
        }
    }

    private void emitNoCallClause(List<ClpPlClause> clauses, String predicate, List<String> headArguments,
            Method method, BasicBlock block, List<BytecodeInstruction> instructions, Translation entryTranslation,
            List<String> methodOutputs, Continuation continuation) {
        if (continuation.kind == ContinuationKind.TERMINAL) {
            Translation translation = translateFrom(instructions, entryTranslation);
            PathLengthRelation projected = projectToMethodOutputs(method, translation, methodOutputs);
            clauses.add(new ClpPlClause(predicate, headArguments,
                    constraintsToStrings(projected.getConstraints()), Collections.emptyList()));
            return;
        }

        Translation translation = continuation.kind == ContinuationKind.BRANCH
                ? translateEdgeFrom(method, block, continuation.successor, instructions, entryTranslation)
                : translateFrom(instructions, entryTranslation);
        List<String> successorArguments = new ArrayList<>(translation.outputVariables());
        successorArguments.addAll(methodOutputs);
        clauses.add(ClpPlClause.step(predicate, headArguments,
                new PathLengthRelation(headArguments, successorArguments, translation.constraints),
                new ClpPlClause.Atom(predicate(method, continuation.successor), successorArguments)));
    }

    private PathLengthRelation projectToMethodOutputs(Method method, Translation translation, List<String> methodOutputs) {
        MethodInterface methodInterface = interfaces.get(method);
        List<PlConstraint> constraints = new ArrayList<>(translation.constraints);
        for (int i = 0; i < methodInterface.outputSlots.size(); i++) {
            SlotRef slot = methodInterface.outputSlots.get(i).resolve(translation);
            constraints.add(PlConstraint.eq(var(methodOutputs.get(i)), var(slot.slot.variable)));
        }
        return new PathLengthRelation(entryVariables(translation.entryFrame), methodOutputs, constraints);
    }

    private void applyCallReturn(Translation translation, CallInstruction call, List<String> calleeOutputs) {
        int actualCount = call.getParameterCount() + 1;
        List<Slot> actuals = new ArrayList<>();
        for (int i = 0; i < actualCount; i++) {
            actuals.add(0, pop(translation, call));
        }

        List<String> returnedActuals = calleeOutputs.subList(0, actualCount);
        String returnValue = calleeOutputs.size() > actualCount ? calleeOutputs.get(actualCount) : null;

        for (SlotRef candidate : translation.remainingSlots()) {
            String replacement = candidate.slot.variable;
            boolean needsUpdate = false;
            for (int i = 0; i < actuals.size(); i++) {
                Slot actual = actuals.get(i);
                if (!mayShare(call, candidate.slot.analysisName, actual.analysisName)) {
                    continue;
                }
                needsUpdate = true;
                if (candidate.slot.variable.equals(actual.variable)) {
                    replacement = returnedActuals.get(i);
                } else {
                    replacement = translation.fresh();
                    if (candidate.slot.kind == ValueKind.REF) {
                        translation.constraints.add(PlConstraint.nonNegative(replacement));
                    }
                }
                break;
            }
            if (needsUpdate) {
                candidate.replace(new Slot(replacement, candidate.slot.analysisName, candidate.slot.kind));
            }
        }

        if (!"void".equals(call.getReturnType())) {
            ValueKind kind = kindOfType(call.getReturnType());
            String result = returnValue == null ? translation.fresh() : returnValue;
            translation.stack.add(new Slot(result, stackName(translation.stack.size()), kind));
            if (kind == ValueKind.REF) {
                translation.constraints.add(PlConstraint.nonNegative(result));
            }
        }
    }

    private Continuation continuation(Method method, BasicBlock block) {
        Set<BasicBlock> successors = method.getBlockSuccessors(block);
        if (successors.isEmpty()) {
            return Continuation.terminal();
        }
        if (successors.size() == 1) {
            return Continuation.edge(successors.iterator().next(), ContinuationKind.FALLTHROUGH);
        }

        List<BasicBlock> ordered = orderedSuccessors(method, block);
        List<Continuation> continuations = new ArrayList<>();
        for (BasicBlock successor : ordered) {
            continuations.add(Continuation.edge(successor, ContinuationKind.BRANCH));
        }
        throw new IllegalStateException("Branch blocks must be handled directly: " + continuations);
    }

    private MethodInterface computeInterface(Method method, MethodShape shape) {
        Frame entry = shape.entryFrames.get(method.getStartBlock());
        if (entry == null) {
            throw new IllegalStateException("Missing entry frame for method " + method.getName());
        }

        List<OutputSlotSpec> outputs = new ArrayList<>();
        int parameterCount = methodParameterKinds(method).size();
        for (int i = 0; i < parameterCount; i++) {
            outputs.add(OutputSlotSpec.local(i));
        }

        boolean hasReturn = !"void".equals(returnTypeOf(method));
        if (hasReturn) {
            outputs.add(OutputSlotSpec.stackTop());
        }

        for (BasicBlock block : method.getCfg().getBlocks()) {
            if (!method.getBlockSuccessors(block).isEmpty()) {
                continue;
            }
            Frame exit = simulate(block.getInstructions(), shape.entryFrames.get(block));
            if (exit.locals.size() < parameterCount) {
                throw new IllegalStateException("Terminal block loses parameters in " + method.getName());
            }
            if (hasReturn && exit.stack.isEmpty()) {
                throw new IllegalStateException("Non-void method without stack result at exit: " + method.getName());
            }
        }

        List<String> outputVariables = new ArrayList<>();
        for (int i = 0; i < outputs.size(); i++) {
            outputVariables.add("O" + i);
        }
        return new MethodInterface(outputVariables, outputs);
    }

    private MethodShape computeShape(Method method) {
        MethodShape shape = new MethodShape();
        Frame start = new Frame(methodParameterKinds(method));
        shape.entryFrames.put(method.getStartBlock(), start);

        Queue<BasicBlock> work = new ArrayDeque<>();
        work.add(method.getStartBlock());
        while (!work.isEmpty()) {
            BasicBlock block = work.remove();
            Frame exit = simulate(block.getInstructions(), shape.entryFrames.get(block));
            shape.exitFrames.put(block, exit);

            for (BasicBlock successor : method.getBlockSuccessors(block)) {
                Frame previous = shape.entryFrames.get(successor);
                if (previous == null) {
                    shape.entryFrames.put(successor, exit);
                    work.add(successor);
                } else if (!previous.sameShape(exit)) {
                    throw new IllegalStateException("Inconsistent frame at " + method.getName()
                            + " block " + successor.getId() + ": " + previous + " vs " + exit);
                }
            }
        }

        return shape;
    }

    private Translation translate(List<BytecodeInstruction> instructions, Frame entryFrame) {
        Translation translation = new Translation(entryFrame);
        for (BytecodeInstruction instruction : instructions) {
            addProgramPointFacts(translation, instruction);
            translateInstruction(translation, instruction);
        }
        return translation;
    }

    private Translation translateFrom(List<BytecodeInstruction> instructions, Translation entryTranslation) {
        Translation translation = entryTranslation.copy();
        for (BytecodeInstruction instruction : instructions) {
            addProgramPointFacts(translation, instruction);
            translateInstruction(translation, instruction);
        }
        return translation;
    }

    private Translation translateEdgeFrom(Method method, BasicBlock block, BasicBlock successor,
            List<BytecodeInstruction> instructions, Translation entryTranslation) {
        if (instructions.isEmpty() || method.getBlockSuccessors(block).size() != 2) {
            return translateFrom(instructions, entryTranslation);
        }
        BytecodeInstruction last = instructions.get(instructions.size() - 1);
        if (!(last instanceof IfEqOfTypeInstruction) && !(last instanceof IfNeOfTypeInstruction)) {
            return translateFrom(instructions, entryTranslation);
        }
        Translation translation = translateFrom(instructions.subList(0, instructions.size() - 1), entryTranslation);
        BasicBlock fallthrough = fallthroughSuccessor(method, block);
        boolean conditionHolds = fallthrough == null || !fallthrough.equals(successor);
        translateCondition(translation, last, conditionHolds);
        return translation;
    }

    private Translation translateEdge(Method method, BasicBlock block, BasicBlock successor, Frame entryFrame) {
        List<BytecodeInstruction> instructions = block.getInstructions();
        if (instructions.isEmpty() || method.getBlockSuccessors(block).size() != 2) {
            return translate(instructions, entryFrame);
        }

        BytecodeInstruction last = instructions.get(instructions.size() - 1);
        if (!(last instanceof IfEqOfTypeInstruction) && !(last instanceof IfNeOfTypeInstruction)) {
            return translate(instructions, entryFrame);
        }

        Translation translation = translate(instructions.subList(0, instructions.size() - 1), entryFrame);
        BasicBlock fallthrough = fallthroughSuccessor(method, block);
        boolean conditionHolds = fallthrough == null || !fallthrough.equals(successor);
        translateCondition(translation, last, conditionHolds);
        return translation;
    }

    private void translateInstruction(Translation t, BytecodeInstruction instruction) {
        if (instruction instanceof LoadInstruction) {
            Slot local = t.locals.get(((LoadInstruction) instruction).getIndex());
            t.stack.add(new Slot(local.variable, stackName(t.stack.size()), local.kind));
        } else if (instruction instanceof StoreInstruction) {
            Slot value = pop(t, instruction);
            int index = ((StoreInstruction) instruction).getIndex();
            ensureLocal(t, index);
            t.locals.set(index, new Slot(value.variable, localName(index), value.kind));
        } else if (instruction instanceof DupInstruction) {
            requireStack(t, 1, instruction);
            Slot top = t.stack.get(t.stack.size() - 1);
            t.stack.add(new Slot(top.variable, stackName(t.stack.size()), top.kind));
        } else if (instruction instanceof NewInstruction) {
            String fresh = t.fresh();
            t.stack.add(new Slot(fresh, stackName(t.stack.size()), ValueKind.REF));
            t.constraints.add(PlConstraint.eq(var(fresh), PlLinearExpression.constant(1)));
        } else if (instruction instanceof ConstInstruction) {
            String fresh = t.fresh();
            ValueKind kind = isIntegerConstant(instruction) ? ValueKind.INT : ValueKind.REF;
            t.stack.add(new Slot(fresh, stackName(t.stack.size()), kind));
            t.constraints.add(PlConstraint.eq(var(fresh),
                    PlLinearExpression.constant(constantPathLength(instruction))));
        } else if (instruction instanceof GetFieldInstruction) {
            Slot object = pop(t, instruction);
            GetFieldInstruction getField = (GetFieldInstruction) instruction;
            String result = t.fresh();
            ValueKind resultKind = getField.isPrimitiveField() ? ValueKind.INT : ValueKind.REF;
            t.stack.add(new Slot(result, stackName(t.stack.size()), resultKind));
            if (getField.isPrimitiveField()) {
                t.constraints.add(PlConstraint.eq(var(result), PlLinearExpression.zero()));
            } else if (isPossiblyCyclic(instruction, object.analysisName)) {
                // Cyclic: result >= object (Definition 37 / Example 41: ŝ^{#s-1} ≥ s̃^{#s-1})
                t.constraints.add(PlConstraint.ge(var(result), var(object.variable)));
            } else {
                t.constraints.add(PlConstraint.ge(var(object.variable), var(result).plusConstant(1)));
            }
        } else if (instruction instanceof PutFieldInstruction) {
            translatePutField(t, instruction);
        } else if (instruction instanceof IfEqOfTypeInstruction) {
            translateCondition(t, instruction, true);
        } else if (instruction instanceof IfNeOfTypeInstruction) {
            translateCondition(t, instruction, true);
        } else if (instruction instanceof AddInstruction) {
            Slot right = pop(t, instruction);
            Slot left = pop(t, instruction);
            String result = t.fresh();
            t.stack.add(new Slot(result, stackName(t.stack.size()), ValueKind.INT));
            t.constraints.add(PlConstraint.eq(var(left.variable).plus(var(right.variable)), var(result)));
        } else if (instruction instanceof CallInstruction) {
            throw new IllegalArgumentException("Calls are handled structurally, not by flat translation: " + instruction);
        } else {
            throw new IllegalArgumentException("Unsupported bytecode instruction in CLP(PL) export: " + instruction);
        }
    }

    private static void translateCondition(Translation t, BytecodeInstruction instruction, boolean conditionHolds) {
        Slot value = pop(t, instruction);
        boolean eqInstruction = instruction instanceof IfEqOfTypeInstruction;
        boolean zeroBranch = eqInstruction == conditionHolds;
        if (zeroBranch) {
            t.constraints.add(PlConstraint.eq(var(value.variable), PlLinearExpression.zero()));
        } else if (value.kind != ValueKind.INT) {
            t.constraints.add(PlConstraint.ge(var(value.variable), PlLinearExpression.constant(1)));
        }
    }

    private static void translatePutField(Translation t, BytecodeInstruction instruction) {
        Slot value = pop(t, instruction);
        Slot object = pop(t, instruction);
        List<SlotRef> candidates = t.remainingSlots();
        boolean objectMayShareWithValue = mayShare(instruction, object.analysisName, value.analysisName);

        for (SlotRef candidate : candidates) {
            if (!mayShare(instruction, candidate.slot.analysisName, object.analysisName)) {
                continue;
            }

            String oldVariable = candidate.slot.variable;
            String fresh = t.fresh();
            candidate.replace(new Slot(fresh, candidate.slot.analysisName, candidate.slot.kind));
            if (candidate.slot.kind == ValueKind.REF) {
                t.constraints.add(PlConstraint.nonNegative(fresh));
            }
            if (!objectMayShareWithValue) {
                t.constraints.add(PlConstraint.ge(var(oldVariable).plus(var(value.variable)), var(fresh)));
            }
        }
    }

    private static void addProgramPointFacts(Translation t, BytecodeInstruction instruction) {
        for (AliasPair pair : aliases(instruction)) {
            String left = t.variableOf(pair.getVar1());
            String right = t.variableOf(pair.getVar2());
            if (left != null && right != null) {
                t.constraints.add(PlConstraint.eq(var(left), var(right)));
            }
        }
        for (Slot slot : t.allSlots()) {
            if (slot.kind == ValueKind.REF) {
                t.constraints.add(PlConstraint.nonNegative(slot.variable));
            }
        }
    }

    private static BasicBlock fallthroughSuccessor(Method method, BasicBlock block) {
        List<BasicBlock> blocks = method.getCfg().getBlocks();
        int index = blocks.indexOf(block);
        if (index >= 0 && index + 1 < blocks.size()) {
            BasicBlock next = blocks.get(index + 1);
            if (method.getBlockSuccessors(block).contains(next)) {
                return next;
            }
        }
        return null;
    }

    private List<BasicBlock> orderedSuccessors(Method method, BasicBlock block) {
        List<BasicBlock> successors = new ArrayList<>(method.getBlockSuccessors(block));
        successors.sort((left, right) -> Integer.compare(left.getId(), right.getId()));
        return successors;
    }

    private static List<ValueKind> methodParameterKinds(Method method) {
        List<ValueKind> kinds = new ArrayList<>();
        kinds.add(ValueKind.REF);
        for (String parameter : parametersOf(method.getSignature())) {
            kinds.add(kindOfType(parameter));
        }
        return kinds;
    }

    private static Frame simulate(List<BytecodeInstruction> instructions, Frame entry) {
        Frame frame = entry.copy();
        for (BytecodeInstruction instruction : instructions) {
            if (instruction instanceof LoadInstruction) {
                frame.stack.add(frame.locals.get(((LoadInstruction) instruction).getIndex()));
            } else if (instruction instanceof StoreInstruction) {
                ValueKind value = popKind(frame, instruction);
                int index = ((StoreInstruction) instruction).getIndex();
                ensureLocal(frame, index);
                frame.locals.set(index, value);
            } else if (instruction instanceof DupInstruction) {
                requireStack(frame, 1, instruction);
                frame.stack.add(frame.stack.get(frame.stack.size() - 1));
            } else if (instruction instanceof NewInstruction) {
                frame.stack.add(ValueKind.REF);
            } else if (instruction instanceof ConstInstruction) {
                frame.stack.add(isIntegerConstant(instruction) ? ValueKind.INT : ValueKind.REF);
            } else if (instruction instanceof GetFieldInstruction) {
                popKind(frame, instruction);
                frame.stack.add(((GetFieldInstruction) instruction).isPrimitiveField() ? ValueKind.INT : ValueKind.REF);
            } else if (instruction instanceof PutFieldInstruction) {
                popKind(frame, instruction);
                popKind(frame, instruction);
            } else if (instruction instanceof IfEqOfTypeInstruction || instruction instanceof IfNeOfTypeInstruction) {
                popKind(frame, instruction);
            } else if (instruction instanceof AddInstruction) {
                popKind(frame, instruction);
                popKind(frame, instruction);
                frame.stack.add(ValueKind.INT);
            } else if (instruction instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instruction;
                for (int i = 0; i < call.getParameterCount() + 1; i++) {
                    popKind(frame, instruction);
                }
                if (!"void".equals(call.getReturnType())) {
                    frame.stack.add(kindOfType(call.getReturnType()));
                }
            } else {
                throw new IllegalArgumentException("Unsupported bytecode instruction in CLP(PL) export: " + instruction);
            }
        }
        return frame;
    }

    private static PlLinearExpression var(String variable) {
        return PlLinearExpression.variable(variable);
    }

    private static List<String> entryVariables(Frame frame) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < frame.locals.size(); i++) {
            result.add("L" + i);
        }
        for (int i = 0; i < frame.stack.size(); i++) {
            result.add("S" + i);
        }
        return result;
    }

    private static String methodPredicate(Method method) {
        return "m_" + sanitize(method.getName());
    }

    private static String helperPredicate(String basePredicate, int index, Continuation continuation) {
        String suffix = continuation.kind == ContinuationKind.TERMINAL ? "term"
                : continuation.successor.getId() + "_" + continuation.kind.name().toLowerCase(Locale.ROOT);
        return basePredicate + "_k" + index + "_" + suffix;
    }

    private static List<String> concat(List<String> left, List<String> right) {
        List<String> result = new ArrayList<>(left);
        result.addAll(right);
        return result;
    }

    private static List<String> freshVariables(Translation translation, int count) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            result.add(translation.fresh());
        }
        return result;
    }

    private static List<String> constraintsToStrings(List<PlConstraint> constraints) {
        if (constraints.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>();
        for (PlConstraint constraint : constraints) {
            result.add(constraint.toClp());
        }
        return result;
    }

    private static int firstCallIndex(List<BytecodeInstruction> instructions) {
        for (int i = 0; i < instructions.size(); i++) {
            if (instructions.get(i) instanceof CallInstruction) {
                return i;
            }
        }
        return -1;
    }

    private static String returnTypeOf(Method method) {
        int colon = method.getSignature().indexOf(':');
        return colon >= 0 ? method.getSignature().substring(colon + 1).trim() : "void";
    }

    private static String sanitize(String input) {
        String result = input.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
        result = result.replaceAll("^_+", "").replaceAll("_+$", "");
        return result.isEmpty() || !Character.isLetter(result.charAt(0)) ? "p_" + result : result;
    }

    private static List<String> parametersOf(String signature) {
        int open = signature.indexOf('(');
        int close = signature.indexOf(')');
        if (open < 0 || close < 0 || close <= open + 1) {
            return new ArrayList<>();
        }

        List<String> result = new ArrayList<>();
        for (String parameter : signature.substring(open + 1, close).split(",")) {
            result.add(parameter.trim());
        }
        return result;
    }

    private static ValueKind kindOfType(String type) {
        return "int".equals(type) ? ValueKind.INT : ValueKind.REF;
    }

    private static boolean isIntegerConstant(BytecodeInstruction instruction) {
        return instruction instanceof ConstInstruction && !"const null".equals(instruction.toString());
    }

    private static int constantPathLength(BytecodeInstruction instruction) {
        return isIntegerConstant(instruction) ? Integer.parseInt(instruction.toString().substring("const ".length())) : 0;
    }

    private static ValueKind popKind(Frame frame, BytecodeInstruction instruction) {
        requireStack(frame, 1, instruction);
        return frame.stack.remove(frame.stack.size() - 1);
    }

    private static Slot pop(Translation t, BytecodeInstruction instruction) {
        requireStack(t, 1, instruction);
        return t.stack.remove(t.stack.size() - 1);
    }

    private static void ensureLocal(Frame frame, int index) {
        while (frame.locals.size() <= index) {
            frame.locals.add(ValueKind.UNKNOWN);
        }
    }

    private static void ensureLocal(Translation t, int index) {
        while (t.locals.size() <= index) {
            int localIndex = t.locals.size();
            t.locals.add(new Slot(t.fresh(), localName(localIndex), ValueKind.UNKNOWN));
        }
    }

    private static void requireStack(Frame frame, int needed, BytecodeInstruction instruction) {
        if (frame.stack.size() < needed) {
            throw new IllegalStateException("Stack underflow before " + instruction);
        }
    }

    private static void requireStack(Translation t, int needed, BytecodeInstruction instruction) {
        if (t.stack.size() < needed) {
            throw new IllegalStateException("Stack underflow before " + instruction);
        }
    }

    private static Set<AliasPair> aliases(BytecodeInstruction instruction) {
        Object result = instruction.getAnalysisResult(Constants.ANALYSIS_RESULT_ALIAS_PAIRS);
        Set<AliasPair> aliases = new HashSet<>();
        if (result instanceof Set<?>) {
            for (Object item : (Set<?>) result) {
                if (item instanceof AliasPair) {
                    aliases.add((AliasPair) item);
                }
            }
        }
        return aliases;
    }

    private static boolean isPossiblyCyclic(BytecodeInstruction instruction, String variable) {
        Object result = instruction.getAnalysisResult(Constants.ANALYSIS_RESULT_CYCLIC_VARS);
        if (result instanceof Set<?>) {
            for (Object item : (Set<?>) result) {
                if (item instanceof CyclicVariable && ((CyclicVariable) item).getVariableName().equals(variable)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean mayShare(BytecodeInstruction instruction, String left, String right) {
        if (left.equals(right)) {
            return true;
        }

        Object result = instruction.getAnalysisResult(Constants.ANALYSIS_RESULT_SHARING_PAIRS);
        if (result instanceof Set<?>) {
            for (Object item : (Set<?>) result) {
                if (item instanceof SharingPair) {
                    SharingPair pair = (SharingPair) item;
                    if ((pair.getVar1().equals(left) && pair.getVar2().equals(right))
                            || (pair.getVar1().equals(right) && pair.getVar2().equals(left))) {
                        return true;
                    }
                }
            }
            return false;
        }

        return true;
    }

    private static String localName(int index) {
        return "l" + index;
    }

    private static String stackName(int index) {
        return "s" + index;
    }

    private enum ValueKind {
        REF,
        INT,
        UNKNOWN
    }

    private enum ContinuationKind {
        TERMINAL,
        FALLTHROUGH,
        BRANCH
    }

    private static final class Continuation {
        private final ContinuationKind kind;
        private final BasicBlock successor;

        private Continuation(ContinuationKind kind, BasicBlock successor) {
            this.kind = kind;
            this.successor = successor;
        }

        private static Continuation terminal() {
            return new Continuation(ContinuationKind.TERMINAL, null);
        }

        private static Continuation edge(BasicBlock successor, ContinuationKind kind) {
            return new Continuation(kind, successor);
        }
    }

    private static final class Frame {
        private final List<ValueKind> locals;
        private final List<ValueKind> stack;

        private Frame(List<ValueKind> locals) {
            this.locals = new ArrayList<>(locals);
            this.stack = new ArrayList<>();
        }

        private Frame(List<ValueKind> locals, List<ValueKind> stack) {
            this.locals = new ArrayList<>(locals);
            this.stack = new ArrayList<>(stack);
        }

        private Frame copy() {
            return new Frame(locals, stack);
        }

        private boolean sameShape(Frame other) {
            return locals.size() == other.locals.size() && stack.size() == other.stack.size();
        }

        @Override
        public String toString() {
            return locals.size() + " locals, " + stack.size() + " stack";
        }
    }

    private static final class MethodShape {
        private final Map<BasicBlock, Frame> entryFrames = new LinkedHashMap<>();
        private final Map<BasicBlock, Frame> exitFrames = new LinkedHashMap<>();
    }

    private static final class MethodInterface {
        private final List<String> outputVariables;
        private final List<OutputSlotSpec> outputSlots;

        private MethodInterface(List<String> outputVariables, List<OutputSlotSpec> outputSlots) {
            this.outputVariables = outputVariables;
            this.outputSlots = outputSlots;
        }
    }

    private static final class OutputSlotSpec {
        private final boolean stack;
        private final int index;

        private OutputSlotSpec(boolean stack, int index) {
            this.stack = stack;
            this.index = index;
        }

        private static OutputSlotSpec local(int index) {
            return new OutputSlotSpec(false, index);
        }

        private static OutputSlotSpec stackTop() {
            return new OutputSlotSpec(true, 0);
        }

        private SlotRef resolve(Translation translation) {
            if (stack) {
                return new SlotRef(translation.stack, translation.stack.size() - 1);
            }
            return new SlotRef(translation.locals, index);
        }
    }

    private static final class Slot {
        private final String variable;
        private final String analysisName;
        private final ValueKind kind;

        private Slot(String variable, String analysisName, ValueKind kind) {
            this.variable = variable;
            this.analysisName = analysisName;
            this.kind = kind;
        }
    }

    private static final class SlotRef {
        private final List<Slot> owner;
        private final int index;
        private Slot slot;

        private SlotRef(List<Slot> owner, int index) {
            this.owner = owner;
            this.index = index;
            this.slot = owner.get(index);
        }

        private void replace(Slot replacement) {
            owner.set(index, replacement);
            slot = replacement;
        }
    }

    private static final class Translation {
        private final Frame entryFrame;
        private final List<Slot> locals = new ArrayList<>();
        private final List<Slot> stack = new ArrayList<>();
        private final List<PlConstraint> constraints = new ArrayList<>();
        private int freshCounter;

        private Translation(Frame frame) {
            this.entryFrame = frame.copy();
            for (int i = 0; i < frame.locals.size(); i++) {
                locals.add(new Slot("L" + i, localName(i), frame.locals.get(i)));
            }
            for (int i = 0; i < frame.stack.size(); i++) {
                stack.add(new Slot("S" + i, stackName(i), frame.stack.get(i)));
            }
        }

        private Translation copy() {
            Translation copy = new Translation(entryFrame);
            copy.locals.clear();
            copy.locals.addAll(locals);
            copy.stack.clear();
            copy.stack.addAll(stack);
            copy.constraints.addAll(constraints);
            copy.freshCounter = freshCounter;
            return copy;
        }

        private Frame toFrame() {
            List<ValueKind> localKinds = new ArrayList<>();
            for (Slot local : locals) {
                localKinds.add(local.kind);
            }
            List<ValueKind> stackKinds = new ArrayList<>();
            for (Slot stackSlot : stack) {
                stackKinds.add(stackSlot.kind);
            }
            return new Frame(localKinds, stackKinds);
        }

        private String fresh() {
            return "T" + freshCounter++;
        }

        private List<String> outputVariables() {
            List<String> result = new ArrayList<>();
            for (Slot local : locals) {
                result.add(local.variable);
            }
            for (Slot stackSlot : stack) {
                result.add(stackSlot.variable);
            }
            return result;
        }

        private List<Slot> allSlots() {
            List<Slot> result = new ArrayList<>(locals);
            result.addAll(stack);
            return result;
        }

        private List<SlotRef> remainingSlots() {
            List<SlotRef> result = new ArrayList<>();
            for (int i = 0; i < locals.size(); i++) {
                result.add(new SlotRef(locals, i));
            }
            for (int i = 0; i < stack.size(); i++) {
                result.add(new SlotRef(stack, i));
            }
            return result;
        }

        private String variableOf(String analysisName) {
            for (Slot slot : allSlots()) {
                if (slot.analysisName.equals(analysisName)) {
                    return slot.variable;
                }
            }
            return null;
        }
    }
}
