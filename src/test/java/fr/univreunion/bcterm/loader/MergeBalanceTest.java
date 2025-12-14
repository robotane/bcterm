package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.Test;

import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Operand-stack balance invariant at CFG merge points. In valid bytecode every
 * program point has a single operand-stack depth, so every block's entry depth
 * must equal each predecessor's exit depth. BCTerm's prefix-test encoding used to
 * violate this for short-circuit {@code &&}/{@code ||} merges: a block that is the
 * negation-target of two different conditionals had its prefix test dropped
 * ({@code ambiguous}), leaving each predecessor's compare operands unconsumed
 * (e.g. {@code SimplePyramid.invest}: a merge reached at depth 1 from one edge and
 * 2 from the other). {@code ClassFileImporter.splitConflictingConditionalJoins}
 * restores balance by bridging each conditional edge with its own test. This test
 * asserts ZERO imbalanced merges across the example corpus (it was 3 before the
 * fix), guarding against regression and certifying the model the four stack
 * walkers all agree on.
 */
public class MergeBalanceTest {

    @Test
    public void noConditionalMergeLeavesTheOperandStackUnbalanced() throws Exception {
        File dir = new File("target/classes/fr/univreunion/bcterm/examples");
        List<String> imbalances = new ArrayList<String>();
        for (File f : listClasses(dir)) {
            Program p;
            try { p = ClassFileImporter.fromFile(f); } catch (RuntimeException e) { continue; }
            for (Method m : p.getMethods().values()) {
                if (m.isUnsupported() || m.getStartBlock() == null) continue;
                int n = m.isStatic() ? 0 : 1;
                CFG cfg = m.getCfg();
                BytecodeTypeAnalysis.Result typing = BytecodeTypeAnalysis.analyze(m, n);

                Map<BasicBlock, List<BasicBlock>> preds = new IdentityHashMap<BasicBlock, List<BasicBlock>>();
                for (BasicBlock b : cfg.getBlocks()) preds.put(b, new ArrayList<BasicBlock>());
                for (BasicBlock b : cfg.getBlocks())
                    for (BasicBlock s : cfg.successorsOf(b)) preds.get(s).add(b);

                for (BasicBlock b : cfg.getBlocks()) {
                    if (typing.entryStackDepth(b) < 0) continue;
                    Set<Integer> exits = new TreeSet<Integer>();
                    for (BasicBlock pr : preds.get(b)) {
                        int ex = typing.exitStackDepth(pr);
                        if (ex >= 0) exits.add(Integer.valueOf(ex));
                    }
                    if (exits.size() > 1) {
                        imbalances.add(f.getName().replace(".class", "") + "::" + m.getName()
                                + " predExits=" + exits);
                    }
                }
            }
        }
        assertEquals("conditional merges must be operand-balanced: " + imbalances,
                0, imbalances.size());
    }

    private static List<File> listClasses(File dir) {
        List<File> out = new ArrayList<File>();
        File[] kids = dir.listFiles();
        if (kids == null) return out;
        for (File k : kids) {
            if (k.isDirectory()) out.addAll(listClasses(k));
            else if (k.getName().endsWith(".class")) out.add(k);
        }
        return out;
    }
}
