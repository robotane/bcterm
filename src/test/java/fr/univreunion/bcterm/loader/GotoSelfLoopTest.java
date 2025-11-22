package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * An unconditional self-branch ({@code goto} whose target is its own block, e.g.
 * {@code 4: goto 4} or {@code while(true){}}) is an infinite loop. The goto-only
 * block translates to no path-length instruction; eliding such an empty block used
 * to silently drop the self-edge, so the loop vanished and the method was unsoundly
 * proved terminating. The importer now keeps an empty block that branches to itself.
 *
 * <p>Fixture: {@code A.<init>} in the committed {@code Init.jar} (Ex6/7) ends with
 * {@code goto} onto itself.
 */
public class GotoSelfLoopTest {

    @Test
    public void emptySelfLoopingBlockIsPreserved() throws Exception {
        File jar = new File("benchmarks/tpdb_julia09/Init.jar");
        assumeTrue("Init.jar must be present", jar.isFile());
        Program program = ClassFileImporter.fromFile(jar);

        Method aInit = null;
        for (Method m : program.getMethods().values()) {
            if ("A".equals(m.getDeclaringClass()) && "<init>".equals(m.getName())) {
                aInit = m;
                break;
            }
        }
        assertNotNull("A.<init> must be loaded", aInit);
        assertNotNull("A.<init> must have a body", aInit.getStartBlock());

        boolean hasSelfLoop = false;
        for (BasicBlock b : aInit.getCfg().getBlocks()) {
            if (aInit.getCfg().successorsOf(b).contains(b)) {
                hasSelfLoop = true;
                break;
            }
        }
        assertTrue("A.<init>'s `goto self` infinite loop must survive as a self-edge "
                + "(else it is unsoundly proved terminating)", hasSelfLoop);
    }
}
