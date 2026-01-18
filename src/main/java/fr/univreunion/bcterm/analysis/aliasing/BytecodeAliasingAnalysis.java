package fr.univreunion.bcterm.analysis.aliasing;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import fr.univreunion.bcterm.bytecode.PopInstruction;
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
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.analysis.Fixpoints;
import fr.univreunion.bcterm.program.Method;

/**
 * Intraprocedural bytecode definite-alias analysis.
 *
 * <p>The analysis exposes the ICTAC 2012 must-alias domain at block entries and
 * around each bytecode instruction.  Variables use the same paper-style names
 * as the sharing and cyclicity analyses: {@code l<i>} for locals,
 * {@code s<i>} for stack positions and {@code t<i>} for fresh bytecode
 * temporaries when needed by consumers.  CFG joins use
 * {@link AliasingState#lub(AliasingState)}, hence pairwise intersection.
 *
 * <p>This class deliberately avoids the older arc/BDD pipeline.  Calls are
 * conservative: call arguments are consumed, heap-dependent expressions are
 * forgotten, remaining local/stack variable equalities are preserved, and a
 * non-void return pushes a fresh top component with no definite aliases.
 */
public final class BytecodeAliasingAnalysis {

    private BytecodeAliasingAnalysis() {}

    public static Result analyze(Method method, int initLocals) {
        CFG cfg = method.getCfg();
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks.isEmpty()) return Result.empty();

        Map<BasicBlock, int[]> frameAt = computeFrames(cfg, blocks.get(0), initLocals);
        Map<BasicBlock, AliasingState> entry =
                new LinkedHashMap<BasicBlock, AliasingState>();
        BasicBlock start = blocks.get(0);
        entry.put(start, AliasingState.empty(initLocals));

        boolean changed;
        int guard = 0;
        int cap = Fixpoints.cap(blocks.size());
        do {
            changed = false;
            guard++;
            for (BasicBlock block : blocks) {
                AliasingState in = entry.get(block);
                int[] frame = frameAt.get(block);
                if (in == null || frame == null) continue;

                Transfer out = transfer(block.getInstructions(), frame[0], frame[1],
                        in, null, null);
                for (BasicBlock succ : cfg.successorsOf(block)) {
                    int[] succFrame = frameAt.get(succ);
                    if (succFrame == null) continue;
                    AliasingState candidate = resize(out, succFrame[0], succFrame[1]);
                    AliasingState previous = entry.get(succ);
                    AliasingState joined = previous == null ? candidate : previous.lub(candidate);
                    if (!joined.equals(previous)) {
                        entry.put(succ, joined);
                        changed = true;
                    }
                }
            }
        } while (changed && guard < cap);
        if (changed) throw Fixpoints.diverged(method, "aliasing", cap);

        Map<BasicBlock, List<AliasingState>> before =
                new LinkedHashMap<BasicBlock, List<AliasingState>>();
        Map<BasicBlock, List<AliasingState>> after =
                new LinkedHashMap<BasicBlock, List<AliasingState>>();
        for (BasicBlock block : blocks) {
            AliasingState in = entry.get(block);
            int[] frame = frameAt.get(block);
            if (in == null || frame == null) continue;
            List<AliasingState> beforeStates = new ArrayList<AliasingState>();
            List<AliasingState> afterStates = new ArrayList<AliasingState>();
            transfer(block.getInstructions(), frame[0], frame[1],
                    in, beforeStates, afterStates);
            before.put(block, Collections.unmodifiableList(beforeStates));
            after.put(block, Collections.unmodifiableList(afterStates));
        }

        return new Result(entry, before, after);
    }

    private static Map<BasicBlock, int[]> computeFrames(CFG cfg, BasicBlock entry, int initLocals) {
        Map<BasicBlock, int[]> frameAt = new LinkedHashMap<BasicBlock, int[]>();
        frameAt.put(entry, new int[]{initLocals, 0});

        Deque<BasicBlock> queue = new ArrayDeque<BasicBlock>();
        queue.add(entry);

        while (!queue.isEmpty()) {
            BasicBlock block = queue.poll();
            int[] frame = frameAt.get(block);
            int[] exit = simulateCounts(block.getInstructions(), frame[0], frame[1]);
            for (BasicBlock succ : cfg.successorsOf(block)) {
                if (!frameAt.containsKey(succ)) {
                    frameAt.put(succ, new int[]{exit[0], exit[1]});
                    queue.add(succ);
                }
            }
        }
        return frameAt;
    }

    private static Transfer transfer(List<BytecodeInstruction> instrs,
                                     int nLocals, int mStack,
                                     AliasingState in,
                                     List<AliasingState> before,
                                     List<AliasingState> after) {
        Transfer t = new Transfer(nLocals, mStack, in);
        for (BytecodeInstruction instr : instrs) {
            if (before != null) before.add(t.aliases);
            t = apply(instr, t);
            if (after != null) after.add(t.aliases);
        }
        return t;
    }

    private static Transfer apply(BytecodeInstruction instr, Transfer in) {
        int nLocals = in.nLocals;
        int mStack = in.mStack;
        AliasingState aliases = in.aliases;

        if (instr instanceof LoadInstruction) {
            int idx = ((LoadInstruction) instr).getIndex();
            Grow g = growLocals(aliases, nLocals, mStack, idx + 1);
            aliases = g.aliases;
            nLocals = g.nLocals;

            Set<AliasExpression> topAliases = new LinkedHashSet<AliasExpression>(
                    aliases.getAliases(idx));
            topAliases.add(AliasExpression.var("l" + idx));
            aliases = aliases.extend(topAliases);
            mStack++;
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof StoreInstruction) {
            int idx = ((StoreInstruction) instr).getIndex();
            Grow g = growLocals(aliases, nLocals, mStack, idx + 1);
            aliases = g.aliases;
            nLocals = g.nLocals;
            if (mStack > 0) {
                int top = nLocals + mStack - 1;
                String topName = "s" + (mStack - 1);
                String destName = "l" + idx;
                Set<AliasExpression> localAliases = new LinkedHashSet<AliasExpression>(
                        aliases.getAliases(top));
                aliases = removeVarsAndFields(aliases,
                        Collections.singleton(topName), Collections.<String>emptySet());
                aliases = aliases.retract();
                mStack--;
                // Kill the destination: storing into local idx overwrites it, so the
                // variable l<idx> and every expression rooted at it (e.g. l<idx>.f)
                // are stale and must leave ALL alias classes. Without this kill,
                // l<idx> lingers in its previous class and normalize re-merges it
                // through the shared variable — the must-alias unsoundness that made
                // `cursor ≡ this` survive `cursor = cursor.next` at a loop head.
                aliases = removeVarsAndFields(aliases,
                        Collections.singleton(destName), Collections.<String>emptySet());
                Set<String> stale = new LinkedHashSet<String>();
                stale.add(topName);
                stale.add(destName);
                localAliases = filterValid(localAliases, variableNames(nLocals, mStack),
                        stale, Collections.<String>emptySet());
                aliases = aliases.withAliases(idx, localAliases);
                aliases = normalize(aliases, nLocals);
            }

        } else if (instr instanceof NewInstruction || instr instanceof ConstInstruction) {
            aliases = aliases.extend();
            mStack++;

        } else if (instr instanceof CatchInstruction) {
            // Handler entry: drop all stack slots, push one exception slot with no
            // definite aliases (Nikolić & Spoto ICTAC 2012 Fig 4 rule #7, CatchArc).
            aliases = aliases.retractTo(nLocals);
            aliases = aliases.extend(new LinkedHashSet<AliasExpression>());
            mStack = 1;
            aliases = normalize(aliases, nLocals);
        } else if (instr instanceof DupInstruction) {
            if (mStack > 0) {
                String topName = "s" + (mStack - 1);
                Set<AliasExpression> dupAliases = new LinkedHashSet<AliasExpression>(
                        aliases.getAliases(nLocals + mStack - 1));
                dupAliases.add(AliasExpression.var(topName));
                aliases = aliases.extend(dupAliases);
                mStack++;
                aliases = normalize(aliases, nLocals);
            } else {
                aliases = aliases.extend();
                mStack++;
            }

        } else if (instr instanceof StackShuffleInstruction) {
            // Must-alias (definite) shuffle, conservative-sound: a value moving to a new
            // position invalidates every definite-alias reference to its old s-name, so we
            // scrub those references and leave each shuffled slot with no known aliases.
            // Dropping must-aliases is always sound (the abstract value is a SUBSET of the
            // definite aliases); the value-id sharing/cyclicity analyses keep this shuffle's
            // full, dup-preserving precision — only this positional domain abstracts it.
            int[] src = StackShuffleInstruction.outputSources(
                    ((StackShuffleInstruction) instr).getKind(), mStack);
            Set<String> moved = new LinkedHashSet<String>();
            for (int i = 0; i < src.length && i < mStack; i++) {
                if (src[i] != i) moved.add("s" + i);   // existing slot whose content changes
            }
            aliases = removeVarsAndFields(aliases, moved, Collections.<String>emptySet());
            List<Set<AliasExpression>> comps = new ArrayList<Set<AliasExpression>>();
            for (int l = 0; l < nLocals; l++) {
                comps.add(new LinkedHashSet<AliasExpression>(aliases.getAliases(l)));
            }
            for (int i = 0; i < src.length; i++) {
                boolean kept = i < mStack && src[i] == i;
                comps.add(kept ? new LinkedHashSet<AliasExpression>(aliases.getAliases(nLocals + i))
                               : new LinkedHashSet<AliasExpression>());
            }
            aliases = AliasingState.of(comps);
            mStack = src.length;
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof GetFieldInstruction) {
            if (mStack > 0) {
                GetFieldInstruction gf = (GetFieldInstruction) instr;
                int top = nLocals + mStack - 1;
                String topName = "s" + (mStack - 1);
                Set<AliasExpression> bases = new LinkedHashSet<AliasExpression>(
                        aliases.getAliases(top));
                bases.add(AliasExpression.var(topName));
                Set<AliasExpression> fieldAliases = new LinkedHashSet<AliasExpression>();
                if (!gf.isPrimitiveField()) {
                    for (AliasExpression base : bases) {
                        AliasExpression e = AliasExpression.fieldAccess(base, gf.getFieldName());
                        if (e != null) fieldAliases.add(e);
                    }
                }
                aliases = removeVarsAndFields(aliases,
                        Collections.singleton(topName), Collections.<String>emptySet());
                aliases = aliases.retract();
                mStack--;
                fieldAliases = filterValid(fieldAliases, variableNames(nLocals, mStack),
                        Collections.singleton(topName), Collections.<String>emptySet());
                aliases = aliases.extend(fieldAliases);
                mStack++;
                aliases = normalize(aliases, nLocals);
            } else {
                aliases = aliases.extend();
                mStack++;
            }

        } else if (instr instanceof PopInstruction) {
            int cnt = Math.min(((PopInstruction) instr).getCount(), mStack);
            Set<String> removed = new LinkedHashSet<String>();
            for (int c = 0; c < cnt; c++) removed.add("s" + (mStack - 1 - c));
            aliases = removeVarsAndFields(aliases, removed, Collections.<String>emptySet());
            aliases = aliases.retractTo(Math.max(nLocals, aliases.size() - cnt));
            mStack -= cnt;
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof PutFieldInstruction) {
            PutFieldInstruction pf = (PutFieldInstruction) instr;
            Set<String> removed = new LinkedHashSet<String>();
            if (mStack > 0) removed.add("s" + (mStack - 1));
            if (mStack > 1) removed.add("s" + (mStack - 2));
            aliases = removeVarsAndFields(aliases, removed,
                    Collections.singleton(pf.getFieldName()));
            int newSize = Math.max(nLocals, aliases.size() - Math.min(2, mStack));
            aliases = aliases.retractTo(newSize);
            mStack = Math.max(0, mStack - 2);
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof AddInstruction || instr instanceof SubInstruction || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
            Set<String> removed = new LinkedHashSet<String>();
            if (mStack > 0) removed.add("s" + (mStack - 1));
            if (mStack > 1) removed.add("s" + (mStack - 2));
            aliases = removeVarsAndFields(aliases, removed, Collections.<String>emptySet());
            int pops = Math.min(2, mStack);
            aliases = aliases.retractTo(aliases.size() - pops);
            mStack -= pops;
            aliases = aliases.extend();
            mStack++;

        } else if (instr instanceof IncInstruction) {
            int idx = ((IncInstruction) instr).getIndex();
            Grow g = growLocals(aliases, nLocals, mStack, idx + 1);
            aliases = g.aliases;
            nLocals = g.nLocals;
            // Reassigning local idx (to a fresh int): kill it everywhere first, as a
            // store does, so it does not linger in its old class (must-alias kill).
            aliases = removeVarsAndFields(aliases,
                    Collections.singleton("l" + idx), Collections.<String>emptySet());
            aliases = aliases.withAliases(idx, Collections.<AliasExpression>emptySet());
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof IfEqOfTypeInstruction
                || instr instanceof IfNeOfTypeInstruction) {
            if (mStack > 0) {
                String topName = "s" + (mStack - 1);
                aliases = removeVarsAndFields(aliases,
                        Collections.singleton(topName), Collections.<String>emptySet());
                aliases = aliases.retract();
                mStack--;
                aliases = normalize(aliases, nLocals);
            }

        } else if (instr instanceof IfCmpInstruction) {
            Set<String> removed = new LinkedHashSet<String>();
            if (mStack > 0) removed.add("s" + (mStack - 1));
            if (mStack > 1) removed.add("s" + (mStack - 2));
            aliases = removeVarsAndFields(aliases, removed, Collections.<String>emptySet());
            int pops = Math.min(2, mStack);
            aliases = aliases.retractTo(aliases.size() - pops);
            mStack -= pops;
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof ArrayLengthInstruction
                || instr instanceof NewArrayInstruction
                || instr instanceof NegInstruction
                || instr instanceof OpaqueUnaryInstruction) {
            // pop the array ref / the dimension counts / the number, push a fresh value
            // (no must-alias). neg is the exact analogue: pop 1, push 1 fresh.
            int dims = instr instanceof NewArrayInstruction
                    ? ((NewArrayInstruction) instr).getDimensions() : 1;
            Set<String> removed = new LinkedHashSet<String>();
            for (int i = 0; i < dims && i < mStack; i++) removed.add("s" + (mStack - 1 - i));
            aliases = removeVarsAndFields(aliases, removed, Collections.<String>emptySet());
            int pops = Math.min(dims, mStack);
            aliases = aliases.retractTo(aliases.size() - pops);
            mStack -= pops;
            aliases = aliases.extend();
            mStack++;
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof ArrayLoadInstruction) {
            // pop index + array, push a fresh element (no must-alias)
            Set<String> removed = new LinkedHashSet<String>();
            if (mStack > 0) removed.add("s" + (mStack - 1));
            if (mStack > 1) removed.add("s" + (mStack - 2));
            aliases = removeVarsAndFields(aliases, removed, Collections.<String>emptySet());
            int pops = Math.min(2, mStack);
            aliases = aliases.retractTo(aliases.size() - pops);
            mStack -= pops;
            aliases = aliases.extend();
            mStack++;
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof ArrayStoreInstruction) {
            // pop value + index + array. A reference store can change heap reachability,
            // so conservatively invalidate field must-aliases (allFieldsMarker).
            Set<String> removed = new LinkedHashSet<String>();
            for (int i = 0; i < 3 && i < mStack; i++) removed.add("s" + (mStack - 1 - i));
            Set<String> fields = ((ArrayStoreInstruction) instr).isReferenceElement()
                    ? allFieldsMarker() : Collections.<String>emptySet();
            aliases = removeVarsAndFields(aliases, removed, fields);
            int pops = Math.min(3, mStack);
            aliases = aliases.retractTo(aliases.size() - pops);
            mStack -= pops;
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof GetStaticInstruction) {
            aliases = aliases.extend();          // push fresh static value
            mStack++;
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof PutStaticInstruction) {
            Set<String> removed = new LinkedHashSet<String>();
            if (mStack > 0) removed.add("s" + (mStack - 1));
            aliases = removeVarsAndFields(aliases, removed, Collections.<String>emptySet());
            int pops = Math.min(1, mStack);
            aliases = aliases.retractTo(aliases.size() - pops);
            mStack -= pops;
            aliases = normalize(aliases, nLocals);

        } else if (instr instanceof CallInstruction) {
            CallInstruction call = (CallInstruction) instr;
            int pops = Math.min(mStack, call.getActualCount());
            Set<String> removed = new LinkedHashSet<String>();
            for (int i = 0; i < pops; i++) removed.add("s" + (mStack - 1 - i));
            aliases = removeVarsAndFields(aliases, removed, allFieldsMarker());
            aliases = aliases.retractTo(aliases.size() - pops);
            mStack -= pops;
            if (!"void".equals(call.getReturnType())) {
                aliases = aliases.extend();
                mStack++;
            }
            aliases = normalize(aliases, nLocals);
        }

        return new Transfer(nLocals, mStack, aliases.truncated());
    }

    private static Set<String> allFieldsMarker() {
        Set<String> marker = new LinkedHashSet<String>();
        marker.add("*");
        return marker;
    }

    private static AliasingState removeVarsAndFields(AliasingState aliases,
                                                     Set<String> removedVars,
                                                     Set<String> removedFields) {
        List<Set<AliasExpression>> components =
                new ArrayList<Set<AliasExpression>>(aliases.size());
        Set<String> validNames = null;
        for (int i = 0; i < aliases.size(); i++) {
            components.add(filterValid(aliases.getAliases(i), validNames,
                    removedVars, removedFields));
        }
        return AliasingState.of(components);
    }

    private static Set<AliasExpression> filterValid(Set<AliasExpression> input,
                                                    Set<String> validNames,
                                                    Set<String> removedVars,
                                                    Set<String> removedFields) {
        Set<AliasExpression> result = new LinkedHashSet<AliasExpression>();
        for (AliasExpression e : input) {
            if (intersects(e.vars(), removedVars)) continue;
            if (removedFields.contains("*") && !e.flds().isEmpty()) continue;
            if (intersects(e.flds(), removedFields)) continue;
            if (validNames != null && !validNames.containsAll(e.vars())) continue;
            result.add(e);
        }
        return result;
    }

    private static boolean intersects(Set<String> a, Set<String> b) {
        for (String s : a) if (b.contains(s)) return true;
        return false;
    }

    private static AliasingState normalize(AliasingState aliases, int nLocals) {
        List<Set<AliasExpression>> components =
                new ArrayList<Set<AliasExpression>>(aliases.size());
        for (int i = 0; i < aliases.size(); i++) {
            components.add(new LinkedHashSet<AliasExpression>(aliases.getAliases(i)));
        }

        boolean changed;
        do {
            changed = false;
            for (int i = 0; i < components.size(); i++) {
                String vi = nameForIndex(i, nLocals);
                Set<AliasExpression> ci = new LinkedHashSet<AliasExpression>(components.get(i));
                for (AliasExpression e : ci) {
                    if (!(e instanceof AliasExpression.Var)) continue;
                    String vj = ((AliasExpression.Var) e).getName();
                    int j = indexOf(vj, nLocals, components.size());
                    if (j < 0) continue;
                    if (components.get(j).add(AliasExpression.var(vi))) changed = true;

                    Set<AliasExpression> union = new LinkedHashSet<AliasExpression>(components.get(i));
                    union.addAll(components.get(j));
                    union.add(AliasExpression.var(vi));
                    union.add(AliasExpression.var(vj));
                    if (components.get(i).addAll(union)) changed = true;
                    if (components.get(j).addAll(union)) changed = true;
                }
            }
        } while (changed);

        Set<String> valid = variableNames(nLocals, aliases.size() - nLocals);
        for (int i = 0; i < components.size(); i++) {
            components.set(i, filterValid(components.get(i), valid,
                    Collections.<String>emptySet(), Collections.<String>emptySet()));
        }
        return AliasingState.of(components).truncated();
    }

    private static Set<String> variableNames(int nLocals, int mStack) {
        Set<String> result = new LinkedHashSet<String>();
        for (int i = 0; i < nLocals; i++) result.add("l" + i);
        for (int i = 0; i < mStack; i++) result.add("s" + i);
        return result;
    }

    private static String nameForIndex(int index, int nLocals) {
        return index < nLocals ? "l" + index : "s" + (index - nLocals);
    }

    private static int indexOf(String name, int nLocals, int size) {
        if (name == null || name.length() < 2) return -1;
        try {
            int idx = Integer.parseInt(name.substring(1));
            if (name.charAt(0) == 'l') return idx < nLocals ? idx : -1;
            if (name.charAt(0) == 's') {
                int pos = nLocals + idx;
                return pos < size ? pos : -1;
            }
        } catch (NumberFormatException ignored) {}
        return -1;
    }

    private static Grow growLocals(AliasingState aliases, int nLocals,
                                   int mStack, int targetLocals) {
        while (nLocals < targetLocals) {
            List<Set<AliasExpression>> components =
                    new ArrayList<Set<AliasExpression>>(aliases.size() + 1);
            for (int i = 0; i < nLocals; i++) {
                components.add(new LinkedHashSet<AliasExpression>(aliases.getAliases(i)));
            }
            components.add(Collections.<AliasExpression>emptySet());
            for (int i = 0; i < mStack; i++) {
                components.add(new LinkedHashSet<AliasExpression>(
                        aliases.getAliases(nLocals + i)));
            }
            aliases = AliasingState.of(components);
            nLocals++;
        }
        return new Grow(aliases, nLocals);
    }

    private static AliasingState resize(Transfer out, int succLocals, int succStack) {
        Grow g = growLocals(out.aliases, out.nLocals, out.mStack, succLocals);
        AliasingState aliases = g.aliases;
        int nLocals = g.nLocals;
        int currentStack = aliases.size() - nLocals;
        while (currentStack < succStack) {
            aliases = aliases.extend();
            currentStack++;
        }
        if (currentStack > succStack) {
            aliases = aliases.retractTo(nLocals + succStack);
        }
        return normalize(aliases, nLocals);
    }

    private static int[] simulateCounts(List<BytecodeInstruction> instrs, int nLocals, int mStack) {
        for (BytecodeInstruction instr : instrs) {
            if (instr instanceof LoadInstruction) {
                int idx = ((LoadInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
                mStack++;
            } else if (instr instanceof StoreInstruction) {
                int idx = ((StoreInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof NewInstruction
                    || instr instanceof ConstInstruction
                    || instr instanceof DupInstruction) {
                mStack++;
            } else if (instr instanceof StackShuffleInstruction) {
                mStack += ((StackShuffleInstruction) instr).stackDelta();
            } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
                /* net 0 */
            } else if (instr instanceof CatchInstruction) {
                mStack = 1;
            } else if (instr instanceof PopInstruction) {
                mStack = Math.max(0, mStack - ((PopInstruction) instr).getCount());
            } else if (instr instanceof PutFieldInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof AddInstruction || instr instanceof SubInstruction || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IncInstruction) {
                int idx = ((IncInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
            } else if (instr instanceof IfEqOfTypeInstruction
                    || instr instanceof IfNeOfTypeInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IfCmpInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof ArrayLengthInstruction) {
                /* net 0 */
            } else if (instr instanceof NewArrayInstruction) {
                mStack = Math.max(0, mStack - ((NewArrayInstruction) instr).getDimensions() + 1);
            } else if (instr instanceof ArrayLoadInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof ArrayStoreInstruction) {
                mStack = Math.max(0, mStack - 3);
            } else if (instr instanceof GetStaticInstruction) {
                mStack++;
            } else if (instr instanceof PutStaticInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                mStack = Math.max(0, mStack - call.getActualCount());
                if (!"void".equals(call.getReturnType())) mStack++;
            }
        }
        return new int[]{nLocals, mStack};
    }

    public static final class Result {
        private final Map<BasicBlock, AliasingState> entryAlias;
        private final Map<BasicBlock, List<AliasingState>> beforeInstruction;
        private final Map<BasicBlock, List<AliasingState>> afterInstruction;

        private Result(Map<BasicBlock, AliasingState> entryAlias,
                       Map<BasicBlock, List<AliasingState>> beforeInstruction,
                       Map<BasicBlock, List<AliasingState>> afterInstruction) {
            this.entryAlias = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, AliasingState>(entryAlias));
            this.beforeInstruction = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<AliasingState>>(beforeInstruction));
            this.afterInstruction = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<AliasingState>>(afterInstruction));
        }

        static Result empty() {
            return new Result(Collections.<BasicBlock, AliasingState>emptyMap(),
                    Collections.<BasicBlock, List<AliasingState>>emptyMap(),
                    Collections.<BasicBlock, List<AliasingState>>emptyMap());
        }

        public AliasingState entryAlias(BasicBlock block) {
            AliasingState aliases = entryAlias.get(block);
            return aliases == null ? AliasingState.empty(0) : aliases;
        }

        public AliasingState before(BasicBlock block, int instructionIndex) {
            List<AliasingState> states = beforeInstruction.get(block);
            if (states == null || instructionIndex < 0 || instructionIndex >= states.size()) {
                return entryAlias(block);
            }
            return states.get(instructionIndex);
        }

        public AliasingState after(BasicBlock block, int instructionIndex) {
            List<AliasingState> states = afterInstruction.get(block);
            if (states == null || instructionIndex < 0 || instructionIndex >= states.size()) {
                return before(block, instructionIndex);
            }
            return states.get(instructionIndex);
        }
    }

    private static final class Transfer {
        final int nLocals;
        final int mStack;
        final AliasingState aliases;

        Transfer(int nLocals, int mStack, AliasingState aliases) {
            this.nLocals = nLocals;
            this.mStack = mStack;
            this.aliases = aliases;
        }
    }

    private static final class Grow {
        final AliasingState aliases;
        final int nLocals;

        Grow(AliasingState aliases, int nLocals) {
            this.aliases = aliases;
            this.nLocals = nLocals;
        }
    }
}
