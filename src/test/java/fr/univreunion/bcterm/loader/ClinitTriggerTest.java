package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Class-initialisation triggering (TOPLAS 2010 Ex6/7). A method that runs a class's
 * static initialiser via {@code new}/{@code getstatic}/{@code putstatic}/
 * {@code invokestatic} gets a synthetic entry block calling that class's
 * {@code <clinit>}, so a diverging initialiser is not silently ignored.
 *
 * <p>{@code Init.n} (committed {@code Init.jar}) is a lone {@code putstatic A.f};
 * {@code A.<clinit>} is {@code int i=0; while(i==0){}} (diverges). Without the
 * trigger {@code n} was unsoundly proved terminating.
 */
public class ClinitTriggerTest {

    @Test
    public void staticFieldWriteTriggersOwnerClinit() throws Exception {
        File jar = new File("benchmarks/tpdb_julia09/Init.jar");
        assumeTrue("Init.jar must be present", jar.isFile());
        Program program = ClassFileImporter.fromFile(jar);

        Method n = null;
        for (Method m : program.getMethods().values()) {
            if ("Init".equals(m.getDeclaringClass()) && "n".equals(m.getName())) {
                n = m;
                break;
            }
        }
        assertNotNull("Init.n must be loaded", n);

        // The entry block must now be a synthetic <clinit> call (the trigger for A).
        BasicBlock entry = n.getStartBlock();
        assertNotNull(entry);
        boolean triggersClinit = false;
        for (BytecodeInstruction instr : entry.getInstructions()) {
            if (instr instanceof CallInstruction
                    && "<clinit>".equals(((CallInstruction) instr).getMethodName())) {
                triggersClinit = true;
                break;
            }
        }
        assertTrue("Init.n's `putstatic A.f` must inject a call to A.<clinit> at entry",
                triggersClinit);
    }

    /**
     * A fabricated SELF-trigger must not be injected: {@code Table.<clinit>} runs
     * {@code new Leaf()}, and with no {@code Leaf.<clinit>} declared the inherited
     * resolution walks back up to {@code Table.<clinit>} itself. By JLS §12.4.2 the
     * re-trigger is a no-op (initialisation already in progress); injecting it makes
     * an unguarded havoc self-loop that drops every {@code Table}-static-touching
     * method to UNKNOWN (Kitten's {@code NonEmptyTable.put} /
     * {@code NonEmptyTable.<init>(String,Object)}).
     */
    @Test
    public void inheritedResolutionMustNotFabricateSelfTrigger() throws Exception {
        File cls = new File("target/classes/fr/univreunion/bcterm/examples/SingletonClinit.class");
        assumeTrue("SingletonClinit.class must exist (run mvn compile first)", cls.isFile());
        Program program = ClassFileImporter.fromFile(cls);

        Method tableClinit = null;
        Method leafAdd = null;
        for (Method m : program.getMethods().values()) {
            if (m.getDeclaringClass().endsWith("SingletonClinit$Table")
                    && "<clinit>".equals(m.getName())) tableClinit = m;
            if (m.getDeclaringClass().endsWith("SingletonClinit$Leaf")
                    && "add".equals(m.getName())) leafAdd = m;
        }
        assertNotNull("SingletonClinit$Table.<clinit> must be loaded", tableClinit);
        assertNotNull("SingletonClinit$Leaf.add must be loaded", leafAdd);

        for (BasicBlock b : tableClinit.getCfg().getBlocks()) {
            for (BytecodeInstruction instr : b.getInstructions()) {
                assertTrue("Table.<clinit>'s `new Leaf` must NOT inject a (self-resolving) "
                                + "<clinit> trigger",
                        !(instr instanceof CallInstruction)
                                || !"<clinit>".equals(((CallInstruction) instr).getMethodName()));
            }
        }

        // Positive control: the guard must only cut the self case — a cross-class
        // trigger whose owner's <clinit> resolves up the ancestor chain (Leaf.add's
        // `new Node` → the inherited Table.<clinit>) is still injected. (Node.add's
        // own `new Node` is same-class and rightly cut by the syntactic guard.)
        boolean leafTriggers = false;
        for (BytecodeInstruction instr : leafAdd.getStartBlock().getInstructions()) {
            if (instr instanceof CallInstruction
                    && "<clinit>".equals(((CallInstruction) instr).getMethodName())) {
                leafTriggers = true;
            }
        }
        assertTrue("Leaf.add's `new Node` must still trigger the inherited Table.<clinit>",
                leafTriggers);
    }
}
