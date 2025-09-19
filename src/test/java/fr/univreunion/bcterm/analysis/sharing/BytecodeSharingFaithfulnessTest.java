package fr.univreunion.bcterm.analysis.sharing;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Set;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Faithfulness of the <em>live</em> {@link BytecodeSharingAnalysis} to the
 * abstract expression/command denotations of Secci &amp; Spoto SAS 2005
 * (Fig 3 / Fig 4), at the bytecode level.
 *
 * <p>{@link ExampleSecciSpotoTest} validates the paper-faithful
 * {@link SharingDenotation} step-by-step against the article's tables, but that
 * domain is <em>not</em> the one wired into the CLP(PL) export — the export uses
 * this bytecode analysis. These tests pin the bytecode analysis to the same
 * closures the paper prescribes for every instruction the export actually
 * supports (new / getfield / putfield / &lt;init&gt; / call), so the live sharing
 * is provably faithful on its supported subset.
 *
 * <p>The fresh-name discipline of the analysis is deterministic: each recording
 * pass starts its temporaries at {@code t0}, so the names below are stable.
 */
public class BytecodeSharingFaithfulnessTest {

    private static Method method(BasicBlock block) {
        CFG cfg = new CFG();
        cfg.addBlock(block);
        return new Method("m", "():void", cfg, TypeEnvironment.empty(), "void");
    }

    // -----------------------------------------------------------------------
    // SE[new κ](sh) = sh ∪ {(res,res)} — a fresh object shares only with itself.
    // -----------------------------------------------------------------------
    @Test
    public void newSharesOnlyWithItself() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),     // s0 = l0
                new NewInstruction("Foo"))); // t0 = new
        BytecodeSharingAnalysis.Result r = BytecodeSharingAnalysis.analyze(method(b), 1);

        Sh after = r.after(b, 1);
        assertTrue("fresh object is non-null (self-pair)", after.contains("t0", "t0"));
        assertFalse("new object does not share with the pre-existing local",
                BytecodeSharingAnalysis.shares(after, "l0", "t0"));
    }

    // -----------------------------------------------------------------------
    // SE[v.f](sh): result reaches the receiver — sh ∪ {(v,res),(res,res)}.
    // -----------------------------------------------------------------------
    @Test
    public void getfieldResultReachesReceiver() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),      // s0 = l0
                new GetFieldInstruction("f"))); // t0 = l0.f
        BytecodeSharingAnalysis.Result r = BytecodeSharingAnalysis.analyze(method(b), 1);

        Sh after = r.after(b, 1);
        assertTrue("(res,res)", after.contains("t0", "t0"));
        assertTrue("result shares with the receiver",
                BytecodeSharingAnalysis.shares(after, "l0", "t0"));
    }

    // -----------------------------------------------------------------------
    // SE[v.f] propagates the receiver's existing reach: if l0 ~ l1 then
    // (l0.f) ~ l1 as well (res inherits sh[v ↦ res]).
    // -----------------------------------------------------------------------
    @Test
    public void getfieldResultInheritsReceiverReach() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),
                new GetFieldInstruction("f")));
        // Seed l0 ~ l1 at entry (caller could not prove them disjoint).
        Set<Long> seed = Collections.singleton(Long.valueOf(0L * 1000L + 1L));
        BytecodeSharingAnalysis.Result r =
                BytecodeSharingAnalysis.analyze(method(b), 2, seed);

        Sh after = r.after(b, 1);
        assertTrue("result inherits everything the receiver reaches",
                BytecodeSharingAnalysis.shares(after, "t0", "l1"));
    }

    // -----------------------------------------------------------------------
    // SC[v.f := w](sh): star-closes the receiver's class with the value's —
    // after l0.f := l1, l0 and l1 share.
    // -----------------------------------------------------------------------
    @Test
    public void putfieldLinksReceiverAndValue() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),   // s0 = l0 (receiver)
                new LoadInstruction(1),   // s1 = l1 (value)
                new PutFieldInstruction("f")));
        BytecodeSharingAnalysis.Result r = BytecodeSharingAnalysis.analyze(method(b), 2);

        assertFalse("disjoint before the write",
                BytecodeSharingAnalysis.shares(r.before(b, 2), "l0", "l1"));
        assertTrue("l0.f := l1 makes the receiver share with the stored value",
                BytecodeSharingAnalysis.shares(r.after(b, 2), "l0", "l1"));
    }

    // -----------------------------------------------------------------------
    // Constructor call <init>(arg): the receiver captures the argument
    // (links receiver ~ arg), modelling the field stores in the body.
    // -----------------------------------------------------------------------
    @Test
    public void constructorLinksReceiverToArgument() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new NewInstruction("Foo"),  // t0 = new
                new DupInstruction(),       // t0, t0
                new LoadInstruction(0),     // t0, t0, l0
                new CallInstruction("Foo.<init>(Foo):void")));
        BytecodeSharingAnalysis.Result r = BytecodeSharingAnalysis.analyze(method(b), 1);

        assertTrue("new Foo(l0) makes the fresh object share with the argument",
                BytecodeSharingAnalysis.shares(r.after(b, 3), "t0", "l0"));
    }

    // -----------------------------------------------------------------------
    // Reference-returning call (unsummarised callee): the result may share
    // with every reference actual — sound worst case of seCall (§5.3).
    // -----------------------------------------------------------------------
    @Test
    public void referenceReturningCallResultSharesWithActuals() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),   // receiver l0
                new LoadInstruction(1),   // arg l1
                new CallInstruction("Foo.get(Foo):Foo")));
        BytecodeSharingAnalysis.Result r = BytecodeSharingAnalysis.analyze(method(b), 2);

        Sh after = r.after(b, 2);
        assertTrue("(res,res) — reference result is tracked", after.contains("t0", "t0"));
        assertTrue("result may share with the receiver",
                BytecodeSharingAnalysis.shares(after, "t0", "l0"));
        assertTrue("result may share with the reference argument",
                BytecodeSharingAnalysis.shares(after, "t0", "l1"));
    }

    // -----------------------------------------------------------------------
    // Primitive-returning call: the result is a value, disjoint from the
    // actuals — precision must be preserved (no spurious sharing).
    // -----------------------------------------------------------------------
    @Test
    public void primitiveReturningCallResultStaysDisjoint() {
        BasicBlock b = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),   // receiver l0
                new CallInstruction("Foo.size():int")));
        BytecodeSharingAnalysis.Result r = BytecodeSharingAnalysis.analyze(method(b), 1);

        Sh after = r.after(b, 1);
        assertFalse("an int result does not share with the receiver",
                BytecodeSharingAnalysis.shares(after, "t0", "l0"));
        assertFalse("an int result is not a tracked reference",
                BytecodeSharingAnalysis.isTracked(after, "t0"));
    }
}
