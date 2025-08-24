package fr.univreunion.bcterm.analysis.aliasing;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import fr.univreunion.bcterm.analysis.aliasing.arcs.GetfieldArc;
import fr.univreunion.bcterm.analysis.aliasing.arcs.LoadArc;
import fr.univreunion.bcterm.analysis.aliasing.arcs.PutfieldArc;
import fr.univreunion.bcterm.analysis.aliasing.arcs.ReturnVoidArc;
import fr.univreunion.bcterm.analysis.aliasing.arcs.StoreArc;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Validates Example 4 / Fig 7 and §1 of Nikolić &amp; Spoto ICTAC 2012
 * ("Definite Expression Aliasing Analysis for Java Bytecode", pp.77-89).
 *
 * <p>The three tests below each build a small ACG manually, run the
 * {@link AliasingAnalysis} chaotic-iteration solver, and assert that the
 * final states match the paper's expected aliases.
 *
 * <p>Test structure:
 * <ol>
 *   <li>§1 example — after {@code aload_0; getfield mCamera} the stack top
 *       is definitely aliased to {@code this.mCamera} (l0.mCamera).</li>
 *   <li>§1 extended — after a subsequent {@code astore_1}, the local l1 is
 *       definitely aliased to l0.mCamera (i.e. x == this.mCamera).</li>
 *   <li>Negative case — a {@code putfield mCamera} downstream destroys the
 *       l0.mCamera alias per canBeAffected Def 8.</li>
 * </ol>
 */
public class ExampleNikolicSpotoTest {

    private static final Map<String, Set<String>> NO_MMF = Collections.emptyMap();

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static TypeEnvironment tau(int locals, int stack, String... namesAndTypes) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (int i = 0; i < namesAndTypes.length; i += 2) {
            m.put(namesAndTypes[i], namesAndTypes[i + 1]);
        }
        return TypeEnvironment.of(locals, stack, m);
    }

    // -----------------------------------------------------------------------
    // Test 1: aload_0 + getfield mCamera → s0 aliases l0.mCamera
    // -----------------------------------------------------------------------

    /**
     * §1 example from Nikolić &amp; Spoto ICTAC 2012, p.77.
     *
     * <p>Method skeleton:
     * <pre>
     *   android.hardware.Camera accessMCamera() {
     *       aload_0;            // push this → s0
     *       getfield mCamera;   // pop this, push this.mCamera → s0
     *       ...
     *   }
     * </pre>
     *
     * <p>After {@code getfield mCamera}, the top-of-stack s0 must be
     * definitely aliased to both {@code l0} (the receiver object) and
     * {@code l0.mCamera} (the field access expression).
     */
    @Test
    public void testGetfieldCreatesFieldAccessAlias() {
        // τ_entry: l0 = this (CameraFragment), no stack
        TypeEnvironment tauEntry = tau(1, 0, "l0", "CameraFragment");
        // τ_after_load: l0, s0 (= this pushed onto stack)
        TypeEnvironment tauAfterLoad = tau(1, 1, "l0", "CameraFragment", "s0", "CameraFragment");
        // τ_after_getfield: l0, s0 (= this.mCamera, Camera type)
        TypeEnvironment tauAfterGetfield = tau(1, 1, "l0", "CameraFragment", "s0", "Camera");

        // Nodes
        ACGNode nEntry = new ACGNode("entry", tauEntry);
        ACGNode nAfterLoad = new ACGNode("after_aload0", tauAfterLoad);
        ACGNode nAfterGetfield = new ACGNode("after_getfield_mCamera", tauAfterGetfield);

        // Entry: method entry, no aliases (top of lattice per ParamPassing rule #16)
        nEntry.setState(AliasingState.empty(1));

        // Build ACG
        ACG acg = new ACG();
        acg.addNode(nEntry);
        acg.addNode(nAfterLoad);
        acg.addNode(nAfterGetfield);

        // aload_0: k=0, srcLocals=1, srcStack=0
        acg.addArc(new LoadArc(nEntry, nAfterLoad, 0, 1, 0));
        // getfield mCamera: receiver s_{j-1} = s0 (top of 1-element stack)
        acg.addArc(new GetfieldArc(nAfterLoad, nAfterGetfield, "mCamera",
                tauAfterLoad, tauAfterGetfield, NO_MMF));

        // Solve
        AliasingAnalysis.solve(acg);

        // --- Assert after aload_0 ---
        AliasingState stAfterLoad = nAfterLoad.getState();
        assertNotNull("nAfterLoad should be reached", stAfterLoad);

        Set<AliasExpression> A0_load = stAfterLoad.getAliases(0); // l0
        Set<AliasExpression> A1_load = stAfterLoad.getAliases(1); // s0

        // Rule #3: A'_k = A_k ∪ {s_j}  →  l0 is now aliased to s0
        assertTrue("After aload_0: l0 aliases s0 (rule #3)",
                A0_load.contains(AliasExpression.var("s0")));
        // Rule #3: A'_{|τ|} = A_k ∪ {l_k}  →  s0 is aliased to l0
        assertTrue("After aload_0: s0 aliases l0 (rule #3)",
                A1_load.contains(AliasExpression.var("l0")));

        // --- Assert after getfield mCamera ---
        AliasingState stAfterGF = nAfterGetfield.getState();
        assertNotNull("nAfterGetfield should be reached", stAfterGF);

        Set<AliasExpression> A1_gf = stAfterGF.getAliases(1); // s0 = field value

        // Rule #5: A'_{|τ|-1} ⊇ {E.f | E unaffected ∧ ¬mightMdf(E,f)}
        // l0 is unaffected (not the receiver slot s_{j-1}) and ¬mightMdf(l0, mCamera)
        // → l0.mCamera must be in A'_1
        AliasExpression l0_mCamera = AliasExpression.fieldAccess(
                AliasExpression.var("l0"), "mCamera");
        assertNotNull("fieldAccess(l0, mCamera) should be constructable", l0_mCamera);
        assertTrue("After getfield mCamera: s0 definitely aliases l0.mCamera (rule #5)",
                A1_gf.contains(l0_mCamera));

        // l0 itself also carried through (it was in the receiver slot's aliases,
        // filtered by canBeAffected — l0 is NOT s_{j-1} so it survives)
        assertTrue("After getfield mCamera: s0 still aliases l0",
                A1_gf.contains(AliasExpression.var("l0")));
    }

    // -----------------------------------------------------------------------
    // Test 2: aload_0 + getfield mCamera + astore_1 → l1 aliases l0.mCamera
    // -----------------------------------------------------------------------

    /**
     * §1 extended: after {@code astore_1} the local variable x (= l1) is
     * definitely aliased to {@code this.mCamera}.
     *
     * <p>Bytecode:
     * <pre>
     *   aload_0          // l0 → s0
     *   getfield mCamera // s0 := l0.mCamera
     *   astore_1         // l1 := s0  →  l1 ≡ l0.mCamera
     * </pre>
     */
    @Test
    public void testStorePreservesFieldAccessAlias() {
        // Method has 2 locals (l0=this, l1=x) + varying stack depth
        TypeEnvironment tauEntry = tau(2, 0, "l0", "CameraFragment", "l1", "Camera");
        TypeEnvironment tauAfterLoad = tau(2, 1,
                "l0", "CameraFragment", "l1", "Camera", "s0", "CameraFragment");
        TypeEnvironment tauAfterGetfield = tau(2, 1,
                "l0", "CameraFragment", "l1", "Camera", "s0", "Camera");
        TypeEnvironment tauAfterStore = tau(2, 0,
                "l0", "CameraFragment", "l1", "Camera");

        ACGNode nEntry     = new ACGNode("entry",        tauEntry);
        ACGNode nAfterLoad = new ACGNode("after_load",   tauAfterLoad);
        ACGNode nAfterGF   = new ACGNode("after_getfield", tauAfterGetfield);
        ACGNode nAfterSt   = new ACGNode("after_store",  tauAfterStore);

        nEntry.setState(AliasingState.empty(2)); // 2 locals, no aliases at entry

        ACG acg = new ACG();
        for (ACGNode n : Arrays.asList(nEntry, nAfterLoad, nAfterGF, nAfterSt)) {
            acg.addNode(n);
        }

        acg.addArc(new LoadArc(nEntry, nAfterLoad, 0, 2, 0));          // aload_0
        acg.addArc(new GetfieldArc(nAfterLoad, nAfterGF, "mCamera",
                tauAfterLoad, tauAfterGetfield, NO_MMF));               // getfield mCamera
        acg.addArc(new StoreArc(nAfterGF, nAfterSt, 1,
                tauAfterGetfield, tauAfterStore, NO_MMF));              // astore_1

        AliasingAnalysis.solve(acg);

        AliasingState stAfterSt = nAfterSt.getState();
        assertNotNull("nAfterStore should be reached", stAfterSt);

        Set<AliasExpression> A1_st = stAfterSt.getAliases(1); // l1

        // Rule #4: A'_k = {E ∈ A_{|τ|-1} | ¬canBeAffected(E, store 1)}
        // A_{|τ|-1} = A_2(s0) = {l0, l0.mCamera}  →  l1 aliases both
        AliasExpression l0_mCamera = AliasExpression.fieldAccess(
                AliasExpression.var("l0"), "mCamera");
        assertNotNull(l0_mCamera);
        assertTrue("After astore_1: l1 definitely aliases l0.mCamera",
                A1_st.contains(l0_mCamera));
        assertTrue("After astore_1: l1 definitely aliases l0",
                A1_st.contains(AliasExpression.var("l0")));
    }

    // -----------------------------------------------------------------------
    // Test 3: putfield mCamera destroys l0.mCamera alias (canBeAffected)
    // -----------------------------------------------------------------------

    /**
     * Negative case: a {@code putfield mCamera} instruction removes any
     * expression containing {@code .mCamera} from downstream alias sets.
     *
     * <p>Def 8 (canBeAffected), FieldAccess case:
     * {@code canBeAffected(E.g, putfield f) = true} when {@code f = g}.
     */
    @Test
    public void testPutfieldDestroysFieldAccessAlias() {
        // Before putfield: l0 (receiver), s0 (value), s1 (receiver on stack)
        // τ has 1 local + 2 stack slots
        TypeEnvironment tauBefore = tau(1, 2,
                "l0", "CameraFragment", "s0", "Camera", "s1", "CameraFragment");
        // After putfield mCamera: pops 2 stack slots, 1 local remains
        TypeEnvironment tauAfter = tau(1, 0, "l0", "CameraFragment");

        ACGNode nBefore = new ACGNode("before_putfield", tauBefore);
        ACGNode nAfter  = new ACGNode("after_putfield",  tauAfter);

        // Set up initial state: l0 has alias l0.mCamera (and l0 itself is trivially in scope)
        AliasExpression l0_mCamera = AliasExpression.fieldAccess(
                AliasExpression.var("l0"), "mCamera");
        assertNotNull(l0_mCamera);

        Set<AliasExpression> withMCamera = new LinkedHashSet<AliasExpression>();
        withMCamera.add(AliasExpression.var("l0"));
        withMCamera.add(l0_mCamera);

        Set<AliasExpression> stackSet = new LinkedHashSet<AliasExpression>();
        stackSet.add(AliasExpression.var("l0")); // s0/s1 also reference l0 somehow

        nBefore.setState(AliasingState.of(Arrays.asList(
                new LinkedHashSet<AliasExpression>(withMCamera), // A_0 (l0)
                new LinkedHashSet<AliasExpression>(stackSet),    // A_1 (s0)
                new LinkedHashSet<AliasExpression>(stackSet)))); // A_2 (s1)

        ACG acg = new ACG();
        acg.addNode(nBefore);
        acg.addNode(nAfter);
        acg.addArc(new PutfieldArc(nBefore, nAfter, "mCamera",
                tauBefore, tauAfter, NO_MMF));

        AliasingAnalysis.solve(acg);

        AliasingState stAfter = nAfter.getState();
        assertNotNull("nAfter should be reached", stAfter);

        Set<AliasExpression> A0_after = stAfter.getAliases(0); // l0
        // canBeAffected(l0.mCamera, putfield mCamera) = TRUE (field matches)
        // → l0.mCamera is filtered out of A_0
        assertFalse("putfield mCamera must destroy l0.mCamera alias in l0's set",
                A0_after.contains(l0_mCamera));
    }

    // -----------------------------------------------------------------------
    // Test 4: exit arc (return void) strips stack expressions
    // -----------------------------------------------------------------------

    /**
     * Fig 4 rule #11: at a void-return exit node, all expressions that
     * reference stack variables ({@code s_i}) are stripped.
     */
    @Test
    public void testReturnVoidStripsStackAliases() {
        // Before return: l0 (this), s0 (some value)
        TypeEnvironment tauBefore = tau(1, 1, "l0", "CameraFragment", "s0", "Camera");
        // After return: exit node has only l0
        TypeEnvironment tauExit = tau(1, 0, "l0", "CameraFragment");

        ACGNode nBefore = new ACGNode("before_return", tauBefore);
        ACGNode nExit   = new ACGNode("exit",          tauExit);

        // l0 aliases both s0 and l0.mCamera; s0 aliases l0
        AliasExpression varL0 = AliasExpression.var("l0");
        AliasExpression varS0 = AliasExpression.var("s0");
        AliasExpression l0_mCamera = AliasExpression.fieldAccess(varL0, "mCamera");
        assertNotNull(l0_mCamera);

        Set<AliasExpression> A0 = new LinkedHashSet<AliasExpression>();
        A0.add(varS0);
        A0.add(l0_mCamera);
        Set<AliasExpression> A1 = new LinkedHashSet<AliasExpression>();
        A1.add(varL0);

        nBefore.setState(AliasingState.of(Arrays.asList(A0, A1)));

        ACG acg = new ACG();
        acg.addNode(nBefore);
        acg.addNode(nExit);
        acg.addArc(new ReturnVoidArc(nBefore, nExit, 1)); // 1 local

        AliasingAnalysis.solve(acg);

        AliasingState stExit = nExit.getState();
        assertNotNull("exit node should be reached", stExit);

        Set<AliasExpression> A0_exit = stExit.getAliases(0); // l0 at exit
        // s0 references a stack variable → removed by noStackElements filter
        assertFalse("s0 must be stripped at exit (rule #11)", A0_exit.contains(varS0));
        // l0.mCamera has no stack variables → kept
        assertTrue("l0.mCamera must survive exit (rule #11)", A0_exit.contains(l0_mCamera));
    }
}
