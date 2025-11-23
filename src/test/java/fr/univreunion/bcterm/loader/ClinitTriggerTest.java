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
}
