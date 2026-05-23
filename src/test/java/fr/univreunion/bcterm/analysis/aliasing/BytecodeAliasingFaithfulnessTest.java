package fr.univreunion.bcterm.analysis.aliasing;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Faithfulness of the <em>live</em> {@link BytecodeAliasingAnalysis} to the
 * definite-alias closures of Nikolić &amp; Spoto, ICTAC 2012 ("Definite
 * Expression Aliasing Analysis for Java Bytecode"), at the bytecode level.
 *
 * <p>{@link ExampleNikolicSpotoTest} validates the paper-faithful
 * {@link AliasingAnalysis} + {@code ACG} solver step-by-step against the
 * article's worked example (the {@code mCamera} field of §1 / Fig 7). That ACG
 * domain is <em>not</em> the one the rest of the engine runs — the CLP(PL)
 * export and the type/nullness consumers query this bytecode dataflow analysis.
 * These tests pin the bytecode analysis to the same closures the paper
 * prescribes for the instructions it supports, so the live must-alias is
 * provably faithful on its supported subset:
 * <ul>
 *   <li>rule #3 ({@code aload k}): the loaded local and the new stack top become
 *       definitely aliased;</li>
 *   <li>rule #5 ({@code getfield f}, reference field): the pushed value is
 *       definitely aliased to the field-access expression {@code receiver.f};</li>
 *   <li>rule #4 ({@code astore k}): the local inherits the stack top's aliases;</li>
 *   <li>Def 8 {@code canBeAffected} ({@code putfield f}): every expression
 *       mentioning field {@code f} is destroyed downstream.</li>
 * </ul>
 *
 * <p>Companion of {@link fr.univreunion.bcterm.analysis.sharing
 * .BytecodeSharingFaithfulnessTest}: it does for definite aliasing what that one
 * does for pair-sharing — makes the faithful ICTAC reference the tested oracle of
 * the live analysis rather than an unwired duplicate.
 */
public class BytecodeAliasingFaithfulnessTest {

    private static Method method(BasicBlock block) {
        CFG cfg = new CFG();
        cfg.addBlock(block);
        return new Method("m", "():void", cfg, TypeEnvironment.empty(), "void");
    }

    private static boolean aliases(AliasingState st, int component, AliasExpression e) {
        return st.getAliases(component).contains(e);
    }

    // -----------------------------------------------------------------------
    // Rule #3: aload_0 makes the local and the new stack top definitely alias.
    // -----------------------------------------------------------------------
    @Test
    public void aloadCreatesReceiverAlias() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0)));           // s0 = l0
        BytecodeAliasingAnalysis.Result r = BytecodeAliasingAnalysis.analyze(method(b), 1);

        AliasingState after = r.after(b, 0);
        assertTrue("l0 aliases s0 (rule #3)", aliases(after, 0, AliasExpression.var("s0")));
        assertTrue("s0 aliases l0 (rule #3)", aliases(after, 1, AliasExpression.var("l0")));
    }

    // -----------------------------------------------------------------------
    // Rule #5: after aload_0; getfield f the pushed value is definitely aliased
    // to the field-access expression l0.f (the popped receiver's own s-name is
    // filtered out, leaving the stable l0.f alias — the paper's whole point).
    // -----------------------------------------------------------------------
    @Test
    public void getfieldCreatesFieldAccessAlias() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),             // s0 = l0
                new GetFieldInstruction("f")));     // s0 = l0.f
        BytecodeAliasingAnalysis.Result r = BytecodeAliasingAnalysis.analyze(method(b), 1);

        AliasingState after = r.after(b, 1);
        AliasExpression l0f = AliasExpression.fieldAccess(AliasExpression.var("l0"), "f");
        assertTrue("field value definitely aliases l0.f (rule #5)", aliases(after, 1, l0f));
        assertFalse("the popped receiver's own stack name does not survive",
                aliases(after, 1, AliasExpression.fieldAccess(AliasExpression.var("s0"), "f")));
    }

    // -----------------------------------------------------------------------
    // Rule #4: astore_1 transfers the stack top's aliases to l1, so after
    // aload_0; getfield f; astore_1 the local l1 is definitely aliased to l0.f.
    // -----------------------------------------------------------------------
    @Test
    public void storePreservesFieldAccessAlias() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),             // s0 = l0
                new GetFieldInstruction("f"),       // s0 = l0.f
                new StoreInstruction(1)));          // l1 = l0.f
        BytecodeAliasingAnalysis.Result r = BytecodeAliasingAnalysis.analyze(method(b), 2);

        AliasingState after = r.after(b, 2);
        AliasExpression l0f = AliasExpression.fieldAccess(AliasExpression.var("l0"), "f");
        assertTrue("l1 definitely aliases l0.f after astore_1 (rule #4)", aliases(after, 1, l0f));
    }

    // -----------------------------------------------------------------------
    // Def 8 (canBeAffected), FieldAccess case: a putfield f destroys every
    // definite alias mentioning field f. Once l1 ≡ l0.f, writing l0.f must drop
    // that alias — this is the soundness of the must-alias domain under mutation.
    // -----------------------------------------------------------------------
    @Test
    public void putfieldDestroysFieldAccessAlias() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),             // s0 = l0
                new GetFieldInstruction("f"),       // s0 = l0.f
                new StoreInstruction(1),            // l1 = l0.f
                new LoadInstruction(0),             // s0 = l0     (receiver)
                new LoadInstruction(0),             // s1 = l0     (dummy ref value)
                new PutFieldInstruction("f")));     // l0.f := ... -> kills .f aliases
        BytecodeAliasingAnalysis.Result r = BytecodeAliasingAnalysis.analyze(method(b), 2);

        AliasExpression l0f = AliasExpression.fieldAccess(AliasExpression.var("l0"), "f");
        assertTrue("precondition: l1 aliases l0.f before the write",
                aliases(r.after(b, 2), 1, l0f));
        assertFalse("putfield f destroys the l0.f alias in l1 (Def 8 canBeAffected)",
                aliases(r.after(b, 5), 1, l0f));
    }

    // -----------------------------------------------------------------------
    // A primitive field carries no definite reference alias: getfield of a prim
    // pushes a value the must-alias domain does not relate to the receiver.
    // -----------------------------------------------------------------------
    @Test
    public void primitiveGetfieldCreatesNoFieldAlias() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),                     // s0 = l0
                new GetFieldInstruction("n", "prim")));     // s0 = (int) l0.n
        BytecodeAliasingAnalysis.Result r = BytecodeAliasingAnalysis.analyze(method(b), 1);

        AliasingState after = r.after(b, 1);
        assertFalse("primitive field value carries no field-access alias",
                aliases(after, 1, AliasExpression.fieldAccess(AliasExpression.var("l0"), "n")));
    }
}
