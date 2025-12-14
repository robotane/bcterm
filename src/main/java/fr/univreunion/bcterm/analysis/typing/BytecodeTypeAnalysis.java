package fr.univreunion.bcterm.analysis.typing;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLengthInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLoadInstruction;
import fr.univreunion.bcterm.bytecode.ArrayStoreInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.NewArrayInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.ShrInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
import fr.univreunion.bcterm.bytecode.CatchInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;

/**
 * Per-slot reference/integer type analysis for path-length.
 *
 * <p>Path-length is non-negative only for variables of <em>non-integer</em>
 * type (Spoto-Mesnard-Payet TOPLAS 2010, Def 24/36: {@code len(i,µ) = i} for
 * {@code i ∈ Z}, which can be negative).  Def 36 therefore restricts the
 * {@code v ≥ 0} constraints to reference-typed variables.  This forward
 * dataflow computes, at every program point, whether each local and stack
 * slot holds a {@link Ty#REF reference}, an {@link Ty#INT integer}, or is
 * {@link Ty#UNKNOWN unknown}.
 *
 * <p>Soundness convention: the {@code ≥0} gate uses {@link TypeFrame#refLocals}
 * / {@link TypeFrame#refStack}, which report {@code true} only for {@link Ty#REF}.
 * An {@link Ty#UNKNOWN} slot is treated as possibly-integer (no {@code ≥0}),
 * the sound side — forcing {@code ≥0} on an integer would be unsound, while
 * omitting it on a reference is merely imprecise.
 */
public final class BytecodeTypeAnalysis {

    private BytecodeTypeAnalysis() {}

    /** Abstract type of a slot for path-length purposes. */
    public enum Ty { REF, INT, UNKNOWN;
        static Ty join(Ty a, Ty b) {
            if (a == b) return a;
            return UNKNOWN;
        }
    }

    // =========================================================================
    // Type frame
    // =========================================================================

    /** Reference/integer status of all locals and stack slots at a point. */
    public static final class TypeFrame {
        private final Ty[] locals;
        private final Ty[] stack;   // index 0 = base of stack

        TypeFrame(Ty[] locals, Ty[] stack) {
            this.locals = locals;
            this.stack = stack;
        }

        public int localCount() { return locals.length; }
        public int stackCount() { return stack.length; }
        public Ty local(int i) { return i >= 0 && i < locals.length ? locals[i] : Ty.UNKNOWN; }
        public Ty stack(int i) { return i >= 0 && i < stack.length ? stack[i] : Ty.UNKNOWN; }

        /** {@code refLocals()[j]} is true iff local j is definitely a reference. */
        public boolean[] refLocals() {
            boolean[] r = new boolean[locals.length];
            for (int i = 0; i < locals.length; i++) r[i] = locals[i] == Ty.REF;
            return r;
        }

        /** {@code refStack()[k]} is true iff stack slot k is definitely a reference. */
        public boolean[] refStack() {
            boolean[] r = new boolean[stack.length];
            for (int i = 0; i < stack.length; i++) r[i] = stack[i] == Ty.REF;
            return r;
        }

        TypeFrame copy() { return new TypeFrame(locals.clone(), stack.clone()); }
    }

    // =========================================================================
    // Result
    // =========================================================================

    public static final class Result {
        private final Map<BasicBlock, TypeFrame[]> frames; // frames[i] = input frame of instr i

        Result(Map<BasicBlock, TypeFrame[]> frames) { this.frames = frames; }

        /** Input type frame just before instruction {@code i} of {@code block}. */
        public TypeFrame before(BasicBlock block, int i) {
            TypeFrame[] fs = frames.get(block);
            if (fs == null || i < 0 || i >= fs.length) return null;
            return fs[i];
        }

        /** Type frame at block entry. */
        public TypeFrame entry(BasicBlock block) { return before(block, 0); }

        /**
         * Operand-stack depth (number of slots, category-2 collapsed to 1) at
         * block entry, or {@code -1} if {@code block} is unreachable. This is the
         * single Kildall-computed source the CLP/ITS exporters use for predicate
         * arities, replacing the ad-hoc per-builder stack-depth walkers — the
         * Kildall fixpoint of TOPLAS 2010 §3 already carries it via {@link
         * TypeFrame#stackCount()}.
         */
        public int entryStackDepth(BasicBlock block) {
            TypeFrame f = entry(block);
            return f == null ? -1 : f.stackCount();
        }

        /** Operand-stack depth at block exit (after its last instruction), or {@code -1}. */
        public int exitStackDepth(BasicBlock block) {
            TypeFrame[] fs = frames.get(block);
            if (fs == null || fs.length == 0) return -1;
            return fs[fs.length - 1].stackCount();
        }
    }

    // =========================================================================
    // Driver
    // =========================================================================

    /**
     * Runs the analysis for {@code method} with {@code initLocals} initial locals
     * (1 + paramCount for virtual, paramCount for static).
     */
    public static Result analyze(Method method, int initLocals) {
        CFG cfg = method.getCfg();
        List<BasicBlock> blocks = cfg.getBlocks();
        Map<BasicBlock, TypeFrame> entry = new HashMap<BasicBlock, TypeFrame>();
        Map<BasicBlock, TypeFrame[]> frames = new HashMap<BasicBlock, TypeFrame[]>();
        if (blocks.isEmpty()) return new Result(frames);

        BasicBlock start = method.getStartBlock() != null ? method.getStartBlock() : blocks.get(0);
        entry.put(start, entryFrame(method, initLocals));

        // Worklist join to a fixpoint on block entry frames. The iteration guard
        // is defensive: in valid bytecode the stack depth at a program point is
        // invariant, so the fixpoint converges quickly — but a malformed CFG (e.g.
        // an unsupported branch that leaves its operand on the stack) would make
        // joinFrames grow a stack without bound and hang. The guard turns that into
        // a (sound, imprecise) early stop instead of a non-terminating export.
        Deque<BasicBlock> work = new ArrayDeque<BasicBlock>();
        work.add(start);
        int guard = 0;
        int cap = 64 * Math.max(1, blocks.size());
        while (!work.isEmpty() && guard++ < cap) {
            BasicBlock b = work.poll();
            TypeFrame in = entry.get(b);
            if (in == null) continue;
            TypeFrame out = replay(b, in, null);
            for (BasicBlock s : cfg.successorsOf(b)) {
                TypeFrame cur = entry.get(s);
                TypeFrame merged = cur == null ? out : joinFrames(cur, out);
                if (cur == null || !sameFrame(cur, merged)) {
                    entry.put(s, merged);
                    work.add(s);
                }
            }
        }

        // Record per-instruction input frames for every reachable block.
        for (BasicBlock b : blocks) {
            TypeFrame in = entry.get(b);
            if (in == null) continue;
            TypeFrame[] perInstr = new TypeFrame[b.getInstructions().size() + 1];
            replay(b, in, perInstr);
            frames.put(b, perInstr);
        }
        return new Result(frames);
    }

    // =========================================================================
    // Internals
    // =========================================================================

    /** Builds the entry frame from the method signature (receiver + params). */
    private static TypeFrame entryFrame(Method method, int initLocals) {
        List<String> params = paramTypes(method.getSignature());
        int nParams = params.size();
        Ty[] locals = new Ty[Math.max(initLocals, nParams)];
        Arrays.fill(locals, Ty.UNKNOWN);
        int base = 0;
        if (initLocals > nParams) {
            // virtual: slot 0 = this (reference)
            if (locals.length > 0) locals[0] = Ty.REF;
            base = 1;
        }
        for (int k = 0; k < nParams && base + k < locals.length; k++) {
            locals[base + k] = tyOf(params.get(k));
        }
        return new TypeFrame(locals, new Ty[0]);
    }

    /**
     * Replays a block from {@code in}. When {@code perInstr != null}, fills
     * {@code perInstr[i]} with the input frame of instruction i (and the exit
     * frame at index {@code size}). Returns the exit frame.
     */
    private static TypeFrame replay(BasicBlock b, TypeFrame in, TypeFrame[] perInstr) {
        List<Ty> locals = new ArrayList<Ty>(Arrays.asList(in.locals));
        Deque<Ty> stack = new ArrayDeque<Ty>(Arrays.asList(in.stack));
        List<BytecodeInstruction> instrs = b.getInstructions();
        for (int i = 0; i < instrs.size(); i++) {
            if (perInstr != null) perInstr[i] = snapshot(locals, stack);
            step(instrs.get(i), locals, stack);
        }
        TypeFrame exit = snapshot(locals, stack);
        if (perInstr != null) perInstr[instrs.size()] = exit;
        return exit;
    }

    private static void step(BytecodeInstruction instr, List<Ty> locals, Deque<Ty> stack) {
        if (instr instanceof LoadInstruction) {
            int i = ((LoadInstruction) instr).getIndex();
            stack.addLast(i >= 0 && i < locals.size() ? locals.get(i) : Ty.UNKNOWN);
        } else if (instr instanceof StoreInstruction) {
            int i = ((StoreInstruction) instr).getIndex();
            Ty t = stack.isEmpty() ? Ty.UNKNOWN : stack.pollLast();
            while (locals.size() <= i) locals.add(Ty.UNKNOWN);
            locals.set(i, t);
        } else if (instr instanceof ConstInstruction) {
            // null is a reference value (len 0, ≥0 holds); a numeric literal is an integer.
            stack.addLast(((ConstInstruction) instr).isNull() ? Ty.REF : Ty.INT);
        } else if (instr instanceof NewInstruction) {
            stack.addLast(Ty.REF);
        } else if (instr instanceof DupInstruction) {
            stack.addLast(stack.isEmpty() ? Ty.UNKNOWN : stack.peekLast());
        } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
            stack.addLast(Ty.INT);                 // negation/conversion of a number is a scalar
        } else if (instr instanceof StackShuffleInstruction) {
            StackShuffleInstruction.apply(((StackShuffleInstruction) instr).getKind(),
                    stack, () -> Ty.UNKNOWN);
        } else if (instr instanceof CatchInstruction) {
            stack.clear();           // handler entry: stack = [exception ref]
            stack.addLast(Ty.REF);
        } else if (instr instanceof PopInstruction) {
            int cnt = ((PopInstruction) instr).getCount();
            for (int c = 0; c < cnt && !stack.isEmpty(); c++) stack.pollLast();
        } else if (instr instanceof GetFieldInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
            stack.addLast(((GetFieldInstruction) instr).isPrimitiveField() ? Ty.INT : Ty.REF);
        } else if (instr instanceof PutFieldInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
            if (!stack.isEmpty()) stack.pollLast();
        } else if (instr instanceof AddInstruction || instr instanceof SubInstruction || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
            if (!stack.isEmpty()) stack.pollLast();
            stack.addLast(Ty.INT);
        } else if (instr instanceof IncInstruction) {
            int i = ((IncInstruction) instr).getIndex();
            while (locals.size() <= i) locals.add(Ty.UNKNOWN);
            locals.set(i, Ty.INT);
        } else if (instr instanceof IfEqOfTypeInstruction
                || instr instanceof IfNeOfTypeInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
        } else if (instr instanceof IfCmpInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
            if (!stack.isEmpty()) stack.pollLast();
        } else if (instr instanceof ArrayLengthInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
            stack.addLast(Ty.INT);                       // length is an int
        } else if (instr instanceof NewArrayInstruction) {
            for (int d = 0; d < ((NewArrayInstruction) instr).getDimensions() && !stack.isEmpty(); d++) {
                stack.pollLast();
            }
            stack.addLast(Ty.REF);                       // array reference
        } else if (instr instanceof ArrayLoadInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
            if (!stack.isEmpty()) stack.pollLast();
            stack.addLast(((ArrayLoadInstruction) instr).isReferenceElement() ? Ty.REF : Ty.INT);
        } else if (instr instanceof ArrayStoreInstruction) {
            for (int d = 0; d < 3 && !stack.isEmpty(); d++) stack.pollLast();
        } else if (instr instanceof GetStaticInstruction) {
            stack.addLast(((GetStaticInstruction) instr).isPrimitive() ? Ty.INT : Ty.REF);
        } else if (instr instanceof PutStaticInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
        } else if (instr instanceof CallInstruction) {
            CallInstruction call = (CallInstruction) instr;
            for (int k = 0; k < call.getActualCount(); k++) {
                if (!stack.isEmpty()) stack.pollLast();
            }
            String ret = call.getReturnType();
            if (!"void".equals(ret)) stack.addLast(tyOf(ret));
        }
    }

    private static TypeFrame snapshot(List<Ty> locals, Deque<Ty> stack) {
        return new TypeFrame(locals.toArray(new Ty[0]), stack.toArray(new Ty[0]));
    }

    private static TypeFrame joinFrames(TypeFrame a, TypeFrame b) {
        int nl = Math.max(a.locals.length, b.locals.length);
        Ty[] locals = new Ty[nl];
        for (int i = 0; i < nl; i++) locals[i] = Ty.join(a.local(i), b.local(i));
        // Stack DEPTH is invariant at a program point in valid bytecode, so the two
        // frames should agree; take MIN (not MAX) of the lengths so a transient
        // mismatch from a malformed CFG can only shrink the modelled stack, never
        // grow it without bound (which would hang the worklist).
        int ns = Math.min(a.stack.length, b.stack.length);
        Ty[] stack = new Ty[ns];
        for (int i = 0; i < ns; i++) stack[i] = Ty.join(a.stack(i), b.stack(i));
        return new TypeFrame(locals, stack);
    }

    private static boolean sameFrame(TypeFrame a, TypeFrame b) {
        return Arrays.equals(a.locals, b.locals) && Arrays.equals(a.stack, b.stack);
    }

    // =========================================================================
    // Signature / type-name parsing
    // =========================================================================

    /** Parses the comma-separated parameter type names from {@code name(t1,t2):ret}. */
    static List<String> paramTypes(String signature) {
        List<String> out = new ArrayList<String>();
        if (signature == null) return out;
        int open = signature.indexOf('(');
        int close = signature.indexOf(')');
        if (open < 0 || close <= open + 1) return out;
        String params = signature.substring(open + 1, close).trim();
        if (params.isEmpty()) return out;
        int depth = 0, last = 0;
        for (int i = 0; i < params.length(); i++) {
            char c = params.charAt(i);
            if (c == '<' || c == '(') depth++;
            else if (c == '>' || c == ')') depth--;
            else if (c == ',' && depth == 0) {
                out.add(params.substring(last, i).trim());
                last = i + 1;
            }
        }
        out.add(params.substring(last).trim());
        return out;
    }

    /** REF for object/array types, INT for primitive numeric types. */
    static Ty tyOf(String typeName) {
        if (typeName == null) return Ty.UNKNOWN;
        String t = typeName.trim();
        if (t.endsWith("[]")) return Ty.REF;   // arrays are references
        switch (t) {
            case "int": case "long": case "short": case "byte":
            case "char": case "boolean": case "float": case "double":
                return Ty.INT;
            case "void":
                return Ty.UNKNOWN;
            default:
                return Ty.REF;
        }
    }
}
