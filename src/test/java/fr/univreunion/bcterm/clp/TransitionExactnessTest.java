package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.Collections;
import java.util.Map;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Validates the path-length exactness classification on real bytecode
 * ({@link fr.univreunion.bcterm.examples.NonTermShapes}). EXACT means the block
 * relation is a tight {@code α ∘ (concrete step)}; LOSSY means it over-approximates.
 * Only an all-EXACT recurrent witness may soundly certify non-termination.
 */
public class TransitionExactnessTest {

    private static final Map<Integer, Integer> NO_CONST = Collections.emptyMap();
    private static final Map<BytecodeInstruction, Integer> NO_GHOST = Collections.emptyMap();

    private static Program load() throws Exception {
        File cls = new File("target/classes/fr/univreunion/bcterm/examples/NonTermShapes.class");
        assertTrue("NonTermShapes.class must be compiled", cls.isFile());
        return ClassFileImporter.fromFile(cls);
    }

    private static Method method(Program p, String name) {
        for (Method m : p.getMethods().values()) {
            if (name.equals(m.getName())) return m;
        }
        throw new AssertionError("method not found: " + name);
    }

    private static boolean allBlocksExact(Method m) {
        CFG cfg = m.getCfg();
        for (BasicBlock b : cfg.getBlocks()) {
            if (TransitionExactness.ofBlock(b, 0, b.getInstructions().size(), NO_CONST, NO_GHOST)
                    == TransitionExactness.Exactness.LOSSY) {
                return false;
            }
        }
        return true;
    }

    /** Stationary no-progress loop: only data movement + exact guards → every block EXACT. */
    @Test
    public void stuckIsAllExact() throws Exception {
        assertTrue("stuck: pure guard/no-progress loop must classify EXACT",
                allBlocksExact(method(load(), "stuck")));
    }

    /** Down-counter: iinc / if_icmp / iload only → every block EXACT (though not stationary). */
    @Test
    public void downCounterIsAllExact() throws Exception {
        assertTrue("down: integer counter arithmetic must classify EXACT",
                allBlocksExact(method(load(), "down")));
    }

    /** Guard reads a primitive field (free integer) → the reading block is LOSSY. */
    @Test
    public void primitiveFieldGuardIsLossy() throws Exception {
        Method m = method(load(), "fieldLoop");
        assertFalse("fieldLoop: a primitive getfield in a guard must make some block LOSSY",
                allBlocksExact(m));

        // And the getfield instruction itself is LOSSY without a ghost promotion.
        boolean sawGetfield = false;
        for (BasicBlock b : m.getCfg().getBlocks()) {
            for (int i = 0; i < b.getInstructions().size(); i++) {
                BytecodeInstruction in = b.getInstructions().get(i);
                if (in instanceof GetFieldInstruction) {
                    sawGetfield = true;
                    assertFalse("primitive getfield must be LOSSY",
                            TransitionExactness.isExact(in, b, i, NO_CONST, NO_GHOST));
                }
            }
        }
        assertTrue("fixture must contain a getfield", sawGetfield);
    }

    /** The classifier's bias: an empty range is vacuously EXACT (no over-approximating step). */
    @Test
    public void emptyRangeIsExact() throws Exception {
        Method m = method(load(), "stuck");
        BasicBlock b = m.getCfg().getBlocks().get(0);
        assertEquals(TransitionExactness.Exactness.EXACT,
                TransitionExactness.ofBlock(b, 0, 0, NO_CONST, NO_GHOST));
    }
}
