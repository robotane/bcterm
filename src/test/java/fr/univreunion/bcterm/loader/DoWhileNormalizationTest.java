package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Regression guard for do-while ({@code normalizePrefixedJoins}) block-list
 * integrity. Lifting the conditional prefix off a bottom-test loop join used to
 * leave the old join in the block list as a stale duplicate — a second block with
 * the same id whose edges had merely been cleared. Blocks are compared by
 * identity, so both survived {@code getBlocks()}, and every downstream pass that
 * iterates the block list (relation building, ITS export) re-emitted the orphan
 * at a clamped stack depth its prefix could not pop from, failing the whole
 * method. Replacing the block <em>in place</em> fixes it.
 *
 * <p>This test asserts, on {@link fr.univreunion.bcterm.examples.DoWhileLoop},
 * (1) no two blocks share an id and (2) no non-entry block is left with zero
 * predecessors — the two structural signatures of the stale-duplicate bug. Stack
 * balance for the same fixture is covered by {@code MergeBalanceTest}; the
 * end-to-end verdicts (all four TERMINATE, and the non-terminating witnesses stay
 * UNKNOWN) are exercised by the prover-level suites.
 */
public class DoWhileNormalizationTest {

    @Test
    public void doWhileJoinsLeaveNoStaleDuplicateBlock() throws Exception {
        File cls = new File("target/classes/fr/univreunion/bcterm/examples/DoWhileLoop.class");
        assertTrue("DoWhileLoop.class must be compiled", cls.isFile());
        Program p = ClassFileImporter.fromFile(cls);

        List<String> dupes = new ArrayList<String>();
        List<String> orphans = new ArrayList<String>();
        for (Method m : p.getMethods().values()) {
            if ("<init>".equals(m.getName()) || m.getStartBlock() == null) continue;
            CFG cfg = m.getCfg();

            Map<Integer, Integer> byId = new HashMap<Integer, Integer>();
            for (BasicBlock b : cfg.getBlocks()) {
                Integer c = byId.get(b.getId());
                byId.put(b.getId(), c == null ? 1 : c + 1);
            }
            for (Map.Entry<Integer, Integer> e : byId.entrySet()) {
                if (e.getValue() > 1) {
                    dupes.add(m.getName() + " id=" + e.getKey() + " x" + e.getValue());
                }
            }

            BasicBlock entry = m.getStartBlock();
            for (BasicBlock b : cfg.getBlocks()) {
                if (b == entry) continue;
                boolean hasPred = false;
                for (BasicBlock other : cfg.getBlocks()) {
                    if (cfg.successorsOf(other).contains(b)) { hasPred = true; break; }
                }
                if (!hasPred) orphans.add(m.getName() + " id=" + b.getId());
            }
        }

        assertEquals("do-while normalisation must not leave duplicate-id blocks: " + dupes,
                0, dupes.size());
        assertEquals("do-while normalisation must not orphan a block (stale join): " + orphans,
                0, orphans.size());
    }
}
