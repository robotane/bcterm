package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Straight-line operand-stack balance for the two cases {@link MergeBalanceTest}
 * (merge points only) cannot reach (soundness audit residuals):
 *
 * <ul>
 *   <li><b>Unpaired {@code Object.<init>}</b> — an explicit {@code new Object()}
 *       ({@code new/dup/invokespecial Object.<init>/pop}) must pop its receiver.
 *       Modelled as a skip it left a phantom reference on the abstract stack
 *       (exit depth 1), which transitive pair-sharing could spuriously link to a
 *       later operand.</li>
 *   <li><b>{@code pop2} over a category-2 value</b> — a discarded {@code long}
 *       ({@code invokestatic ...()J; pop2}) is one element in the abstract stack,
 *       so {@code pop2} drops one element, not two. A fixed two-slot pop under-flowed
 *       the stack.</li>
 * </ul>
 *
 * Fixture {@link fr.univreunion.bcterm.examples.StackBalance}.
 */
public class StackBalanceTest {

    private Program program;

    @Before
    public void load() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/StackBalance.class");
        Assume.assumeTrue("StackBalance.class must exist (run mvn compile first)", f.exists());
        program = ClassFileImporter.fromFile(f);
    }

    /** new Object() must pop its receiver: two pops (receiver + discard), exit depth 0. */
    @Test
    public void unpairedObjectInitPopsItsReceiver() {
        Method m = program.getMethods().get("discardNewObject");
        assertTrue("fixture method discardNewObject must load", m != null && !m.isUnsupported());

        // Mechanism: the Object.<init> now contributes a pop, so the body has TWO pops
        // (the receiver pop from <init> and the statement-discard pop) — one before the fix.
        assertEquals("Object.<init> must pop its receiver (2 pops total)",
                2, countPops(m));

        // Consequence: a void straight-line method leaves the stack balanced at exit.
        assertBalanced(m);
    }

    /** pop2 over a single long discards one element, not two: exit depth 0, no underflow. */
    @Test
    public void pop2OverCategory2DropsOneElement() {
        Method m = program.getMethods().get("discardLong");
        assertTrue("fixture method discardLong must load", m != null && !m.isUnsupported());

        // Mechanism: the lone pop2 resolved to a width-1 pop (one abstract element).
        List<PopInstruction> pops = pops(m);
        assertEquals("discardLong must have exactly one pop", 1, pops.size());
        assertEquals("pop2 over a category-2 value drops ONE abstract element",
                1, pops.get(0).getCount());

        // Consequence: no under-flow, balanced at exit.
        assertBalanced(m);
    }

    // --- helpers -----------------------------------------------------------

    private static List<PopInstruction> pops(Method m) {
        List<PopInstruction> out = new ArrayList<PopInstruction>();
        for (BasicBlock b : m.getCfg().getBlocks())
            for (BytecodeInstruction i : b.getInstructions())
                if (i instanceof PopInstruction) out.add((PopInstruction) i);
        return out;
    }

    private static int countPops(Method m) {
        return pops(m).size();
    }

    /** Every reachable block exits at depth >= 0, and every terminal block at exactly 0. */
    private static void assertBalanced(Method m) {
        BytecodeTypeAnalysis.Result typing =
                BytecodeTypeAnalysis.analyze(m, m.isStatic() ? 0 : 1);
        for (BasicBlock b : m.getCfg().getBlocks()) {
            int exit = typing.exitStackDepth(b);
            if (exit < 0) continue;   // unreachable / not typed — skip like MergeBalanceTest
            assertTrue(m.getName() + ": block exit depth must not underflow, was " + exit,
                    exit >= 0);
            if (m.getCfg().successorsOf(b).isEmpty()) {
                assertEquals(m.getName() + ": void method must end with an empty operand stack",
                        0, exit);
            }
        }
    }
}
