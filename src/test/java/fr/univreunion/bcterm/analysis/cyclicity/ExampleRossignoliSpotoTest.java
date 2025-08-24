package fr.univreunion.bcterm.analysis.cyclicity;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Before;
import org.junit.Test;

import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.analysis.sharing.SharingDenotation;
import fr.univreunion.bcterm.analysis.sharing.SharingDomain;
import fr.univreunion.bcterm.analysis.sharing.SharingPair;
import fr.univreunion.bcterm.analysis.sharing.SVtau;
import fr.univreunion.bcterm.denotational.AbstractDenotation;
import fr.univreunion.bcterm.denotational.Interpretation;
import fr.univreunion.bcterm.program.ClassHierarchy;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Validates Example 11 of Rossignoli &amp; Spoto VMCAI 2006 (pp.105-107).
 *
 * <p>Program: {@code ForeignSubs.foreign()} from Figure 1 (p.96):
 * <pre>
 *   ForeignSubs foreign() with temp:Subs, sub:Person {
 *     sub := this.subscriber;   // program point *
 *     out := new ForeignSubs;
 *     temp := this.next;
 *     if (temp = null) then {} else out.next := temp.foreign();
 *     out.subscriber := sub;
 *     out.numOfChannels := this.numOfChannels  // primitive — irrelevant, omitted
 *   }
 * </pre>
 *
 * <p>Assertions:
 * <ol>
 *   <li>{@code sub} is non-cyclic at program point {@code *} (after the first statement).</li>
 *   <li>{@code out} is non-cyclic at method exit (nc restricted to output vars = {out}).</li>
 *   <li>One application of the transformer from the bottom interpretation (Example 10)
 *       already reaches a fixpoint (Example 11 / 16).</li>
 * </ol>
 *
 * <p>Sharing information is pre-computed by tracing
 * {@link SharingDenotation} through {@code ForeignSubs.foreign} with
 * sh_init = {(this,this)} and the bottom sharing interpretation. These sharing
 * states are used by the SE-step of Figure 4.
 */
public class ExampleRossignoliSpotoTest {

    // -----------------------------------------------------------------------
    // Hierarchy: Object < Person, Object < Subs < ForeignSubs
    //   F(Subs) = F(ForeignSubs) = {subscriber:Person, next:Subs}
    // -----------------------------------------------------------------------
    private ClassHierarchy hierarchy;

    // scope(ForeignSubs.foreign) = {this:ForeignSubs, out:ForeignSubs, sub:Person, temp:Subs}
    private TypeEnvironment tau;
    private SVtau sv;

    // NC_τ = {sub}  (Person is non-cyclical; ForeignSubs and Subs are cyclical)
    private Set<String> ncTau;

    // dom(τ) = {this, out, sub, temp}
    private Set<String> domTau;

    // Bottom NC interpretation (Example 10): every method maps nc to {out}
    private Interpretation<NC> I;

    // Pre-computed sharing states (traced via SharingDenotation, sh_init={(this,this)})
    private Sh shAfterSub;       // after: sub := this.subscriber
    private Sh shAfterOut;       // after: out := new ForeignSubs
    private Sh shAtCall;         // after: temp := this.next  (= sharing at temp.foreign() call)
    private Sh shAfterCall;      // after: seCall for temp.foreign() (used for setField check)

    @Before
    public void setUp() {
        // -----------------------------------------------------------------------
        // Class hierarchy from Figure 1 / Example 1 of R-S VMCAI 2006
        // -----------------------------------------------------------------------
        hierarchy = ClassHierarchy.builder()
            .addClass("Object", null)
            .addClass("Person", "Object")
            .addClass("Subs",   "Object")
            .addClass("ForeignSubs", "Subs")
            .addRefField("Subs",        "subscriber", "Person")
            .addRefField("Subs",        "next",       "Subs")
            .addRefField("ForeignSubs", "subscriber", "Person")
            .addRefField("ForeignSubs", "next",       "Subs")
            .build();

        // scope(ForeignSubs.foreign) per Def 2
        Map<String, String> scopeTypes = new LinkedHashMap<String, String>();
        scopeTypes.put("this",  "ForeignSubs");
        scopeTypes.put("out",   "ForeignSubs");
        scopeTypes.put("sub",   "Person");
        scopeTypes.put("temp",  "Subs");
        tau = TypeEnvironment.of(4, 0, scopeTypes);
        sv  = new SVtau(tau, hierarchy);

        domTau = new LinkedHashSet<String>(scopeTypes.keySet());

        // NC_τ: variables of non-cyclical static type.
        // Person is non-cyclical (C(Person) = ∅, Example 7).
        // Subs/ForeignSubs are cyclical (Subs ∈ C(Subs), Example 8).
        ncTau = Collections.singleton("sub");

        // Bottom NC interpretation (Example 10):
        //   I(Subs.foreign)(nc) = I(ForeignSubs.foreign)(nc) = {out} for all nc.
        final AbstractDenotation<NC> bottomDen = nc -> NC.of("out");
        Map<String, AbstractDenotation<NC>> table = new LinkedHashMap<String, AbstractDenotation<NC>>();
        table.put("Subs.foreign()",        bottomDen);
        table.put("ForeignSubs.foreign()", bottomDen);
        I = Interpretation.of(table);

        // -----------------------------------------------------------------------
        // Pre-compute sharing states via SharingDenotation
        // Traced through ForeignSubs.foreign with sh_init = {(this,this)}.
        // -----------------------------------------------------------------------
        // τ extended with res:Person (for seField subscriber)
        Map<String, String> withResPerson = new LinkedHashMap<String, String>(scopeTypes);
        withResPerson.put("res", "Person");
        SVtau svWithResPerson = new SVtau(TypeEnvironment.of(5, 0, withResPerson), hierarchy);

        // τ extended with res:ForeignSubs (for seNew ForeignSubs and seCall)
        Map<String, String> withResFS = new LinkedHashMap<String, String>(scopeTypes);
        withResFS.put("res", "ForeignSubs");
        SVtau svWithResFS = new SVtau(TypeEnvironment.of(5, 0, withResFS), hierarchy);

        // τ extended with res:Subs (for seField next)
        Map<String, String> withResSubs = new LinkedHashMap<String, String>(scopeTypes);
        withResSubs.put("res", "Subs");
        SVtau svWithResSubs = new SVtau(TypeEnvironment.of(5, 0, withResSubs), hierarchy);

        // Bottom sharing interpretation for the Subs.foreign / ForeignSubs.foreign calls
        // needed during sharing computation: I_sh(κ.m)({(this,this)}) = {(out,out)}
        final AbstractDenotation<Sh> shBottomDen = sh -> {
            if (!sh.contains("this", "this")) return Sh.empty();
            return Sh.pair("out", "out");
        };
        Map<String, AbstractDenotation<Sh>> shTable = new LinkedHashMap<String, AbstractDenotation<Sh>>();
        shTable.put("Subs.foreign()",        shBottomDen);
        shTable.put("ForeignSubs.foreign()", shBottomDen);
        Interpretation<Sh> Ish = Interpretation.of(shTable);
        SharingDomain shDom = new SharingDomain(sv);

        // Trace sharing through the body, starting from sh_init = {(this,this)}
        Sh sh0 = sh("this", "this");

        // s1: sub := this.subscriber
        AbstractDenotation<Sh> shS1 = SharingDenotation.scAssign("sub",
                SharingDenotation.seField("this", "res", svWithResPerson));
        shAfterSub = shS1.apply(sh0);
        // Expected: {(this,this),(this,sub),(sub,sub)}

        // s2: out := new ForeignSubs
        AbstractDenotation<Sh> shS2 = SharingDenotation.scAssign("out",
                SharingDenotation.seNew("res", svWithResFS));
        shAfterOut = shS2.apply(shAfterSub);
        // Expected: {(this,this),(this,sub),(sub,sub),(out,out)}

        // s3: temp := this.next
        AbstractDenotation<Sh> shS3 = SharingDenotation.scAssign("temp",
                SharingDenotation.seField("this", "res", svWithResSubs));
        shAtCall = shS3.apply(shAfterOut);
        // Expected: {(this,this),(this,sub),(sub,sub),(out,out),(this,temp),(temp,temp),(temp,sub)}

        // seCall for temp.foreign() using bottom sharing interpretation
        List<String> noParams = Collections.emptyList();
        List<String> receiverClasses = Arrays.asList("Subs", "ForeignSubs");
        AbstractDenotation<Sh> seCallDenot = SharingDenotation.seCall(
                "temp", noParams, "res", "foreign()", Ish, receiverClasses, sv);
        shAfterCall = seCallDenot.apply(shAtCall);
        // Expected: shAtCall + {(res,res),(res,temp),(this,res),(res,sub)}
        // Crucially: (out,res) ∉ shAfterCall → res does NOT share with out
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static Set<String> setOf(String... vars) {
        return new LinkedHashSet<String>(Arrays.asList(vars));
    }

    private static NC nc(String... vars) {
        return NC.of(setOf(vars));
    }

    private static Sh sh(String... pairs) {
        SharingPair[] ps = new SharingPair[pairs.length / 2];
        for (int i = 0; i < pairs.length; i += 2) {
            ps[i / 2] = new SharingPair(pairs[i], pairs[i + 1]);
        }
        return Sh.of(ps);
    }

    // -----------------------------------------------------------------------
    // Test 1: NC_τ domain structure
    // -----------------------------------------------------------------------

    @Test
    public void testDomainStructure() {
        CyclicityDomain dom = new CyclicityDomain(domTau);

        // ⊥ = dom(τ) = {this, out, sub, temp}
        assertEquals("bottom = dom(τ)", domTau, dom.bottom().getVars());

        // a ⊑ b iff b ⊆ a (inverse inclusion)
        NC big   = nc("this", "out", "sub", "temp");
        NC small = nc("out", "sub");
        assertTrue("big ⊑ small (small ⊆ big)", dom.leq(big, small));
        assertFalse("small ⋢ big",               dom.leq(small, big));

        // ⊔ = ∩
        NC joined = dom.lub(big, small);
        assertEquals("big ⊔ small = small", small, joined);
    }

    // -----------------------------------------------------------------------
    // Test 2: NC element operations
    // -----------------------------------------------------------------------

    @Test
    public void testNCOperations() {
        NC a = nc("out", "sub", "temp");
        assertEquals(nc("out", "sub"),             a.withoutVar("temp"));
        assertEquals(nc("out", "sub", "temp", "x"),a.withVar("x"));
        assertEquals(nc("out"),                    a.intersect(nc("out", "this")));
        assertEquals(nc("out", "sub", "temp", "x"),a.union(nc("x")));
        assertEquals(nc("out", "sub", "t2"),       a.renameVar("temp", "t2"));
        assertFalse("x ∉ a", a.contains("x"));
        assertTrue("out ∈ a", a.contains("out"));
    }

    // -----------------------------------------------------------------------
    // Test 3: sharing states pre-computed correctly
    // -----------------------------------------------------------------------

    @Test
    public void testSharingStates() {
        // After sub := this.subscriber: this and sub share (via subscriber field path)
        assertTrue("(this,sub) ∈ sh_after_sub", shAfterSub.contains("this", "sub"));
        assertTrue("(sub,sub) ∈ sh_after_sub",  shAfterSub.contains("sub",  "sub"));
        assertFalse("(out,out) ∉ sh_after_sub", shAfterSub.contains("out",  "out"));

        // After temp := this.next: temp shares with this (and sub)
        assertTrue("(this,temp) ∈ sh_at_call",  shAtCall.contains("this", "temp"));
        assertTrue("(temp,temp) ∈ sh_at_call",  shAtCall.contains("temp", "temp"));
        assertTrue("(temp,sub) ∈ sh_at_call",   shAtCall.contains("temp", "sub"));

        // After seCall(temp.foreign()): res does NOT share with out (key for setField)
        assertFalse("(out,res) ∉ sh_after_call", shAfterCall.contains("out", "res"));
        assertTrue("(res,res) ∈ sh_after_call",  shAfterCall.contains("res", "res"));
    }

    // -----------------------------------------------------------------------
    // Test 4: sub is non-cyclic at program point * (Example 11, Fig 6 p.106)
    // -----------------------------------------------------------------------

    @Test
    public void testExample11_subNonCyclicAtStar() {
        // Initial nc for the body (Def 13): nc_input ∪ {out, sub, temp}
        // nc_input = ∅ (this has cyclical type, NC_input = ∅)
        NC nc0 = nc("out", "sub", "temp");

        // sub := this.subscriber  — subscriber has Person type = non-cyclical
        AbstractDenotation<NC> step1 = CyclicityDenotation.nccAssign("sub",
                CyclicityDenotation.nceField("this", "res", true));
        NC nc1 = step1.apply(nc0);

        // sub must remain non-cyclic at program point *
        assertTrue("sub ∈ nc at point *", nc1.contains("sub"));
        assertEquals("nc at point * = {out,sub,temp}", nc("out", "sub", "temp"), nc1);
    }

    // -----------------------------------------------------------------------
    // Test 5: full body — out non-cyclic at exit  (Example 11)
    // -----------------------------------------------------------------------

    @Test
    public void testExample11_outNonCyclicAtExit() {
        AbstractDenotation<NC> body = buildForeignSubsBody();

        NC nc0 = nc("out", "sub", "temp");   // body start (nc_input=∅)
        NC ncFinal = body.apply(nc0);

        // Restriction to output variables {out}
        NC ncOut = ncFinal.intersect(Collections.singleton("out"));
        assertEquals("output nc restricted to {out} = {out}", NC.of("out"), ncOut);
    }

    // -----------------------------------------------------------------------
    // Test 6: one transformer application reaches fixpoint (Example 11/16)
    // -----------------------------------------------------------------------

    @Test
    public void testExample11_fixpoint() {
        // Bottom interpretation I maps every method to {out}.
        // I' (one application of Def 13 transformer) must equal I for both methods.
        AbstractDenotation<NC> body = buildForeignSubsBody();

        // For nc_input = ∅ (the only interesting case since NC_input = ∅)
        NC ncStart = nc("out", "sub", "temp");  // ∅ ∪ {out,sub,temp}
        NC ncResult = body.apply(ncStart);
        NC ncOutput = ncResult.intersect(Collections.singleton("out"));

        assertEquals("I'(ForeignSubs.foreign)(∅)|_{out} = {out}", NC.of("out"), ncOutput);

        // Verify it matches I (bottom): I(ForeignSubs.foreign)(∅) = {out}
        NC iResult = I.of("ForeignSubs.foreign()").apply(NC.empty());
        assertEquals("I = I': fixpoint reached in one step", iResult, ncOutput);
    }

    // -----------------------------------------------------------------------
    // Test 7: intermediate NC steps match Fig 6 trace
    // -----------------------------------------------------------------------

    @Test
    public void testExample11_stepByStep() {
        List<String> receiverClasses = Arrays.asList("Subs", "ForeignSubs");
        NC nc0 = nc("out", "sub", "temp");

        // s1: sub := this.subscriber  (Person type = non-cyclical)
        NC nc1 = CyclicityDenotation.nccAssign("sub",
                CyclicityDenotation.nceField("this", "res", true))
                .apply(nc0);
        assertEquals("nc after sub:=this.subscriber", nc("out", "sub", "temp"), nc1);

        // s2: out := new ForeignSubs
        NC nc2 = CyclicityDenotation.nccAssign("out",
                CyclicityDenotation.nceNew("res"))
                .apply(nc1);
        assertEquals("nc after out:=new ForeignSubs", nc("out", "sub", "temp"), nc2);

        // s3: temp := this.next  (Subs type = cyclical, this ∉ nc)
        NC nc3 = CyclicityDenotation.nccAssign("temp",
                CyclicityDenotation.nceField("this", "res", false))
                .apply(nc2);
        assertEquals("nc after temp:=this.next", nc("out", "sub"), nc3);

        // s4: if (temp=null) then {} else out.next:=temp.foreign()
        AbstractDenotation<NC> nceCallDenot = CyclicityDenotation.nceCall(
                "temp", Collections.<String>emptyList(), "res",
                "foreign()", I, receiverClasses,
                shAtCall, ncTau, domTau);
        AbstractDenotation<NC> elseBranch = CyclicityDenotation.nccFieldAssign(
                "out", "next", nceCallDenot,
                false,           // next has Subs type = cyclical
                shAfterCall, ncTau, domTau);
        NC nc4 = CyclicityDenotation.nccIfVarEqNull(
                "temp",
                CyclicityDenotation.nccEmpty(),
                elseBranch)
                .apply(nc3);
        assertEquals("nc after if-temp-null block", nc("out", "sub"), nc4);

        // s5: out.subscriber := sub  (subscriber: Person = non-cyclical)
        NC nc5 = CyclicityDenotation.nccFieldAssign(
                "out", "subscriber",
                CyclicityDenotation.nceVar("sub", "res"),
                true,            // subscriber has Person type = non-cyclical
                shAfterCall, ncTau, domTau)
                .apply(nc4);
        assertEquals("nc after out.subscriber:=sub", nc("out", "sub"), nc5);
    }

    // -----------------------------------------------------------------------
    // Helper: build the body denotation for ForeignSubs.foreign
    // -----------------------------------------------------------------------

    private AbstractDenotation<NC> buildForeignSubsBody() {
        List<String> receiverClasses = Arrays.asList("Subs", "ForeignSubs");

        AbstractDenotation<NC> s1 = CyclicityDenotation.nccAssign("sub",
                CyclicityDenotation.nceField("this", "res", true));

        AbstractDenotation<NC> s2 = CyclicityDenotation.nccAssign("out",
                CyclicityDenotation.nceNew("res"));

        AbstractDenotation<NC> s3 = CyclicityDenotation.nccAssign("temp",
                CyclicityDenotation.nceField("this", "res", false));

        AbstractDenotation<NC> nceCallDenot = CyclicityDenotation.nceCall(
                "temp", Collections.<String>emptyList(), "res",
                "foreign()", I, receiverClasses,
                shAtCall, ncTau, domTau);
        AbstractDenotation<NC> elseBranch = CyclicityDenotation.nccFieldAssign(
                "out", "next", nceCallDenot,
                false, shAfterCall, ncTau, domTau);
        AbstractDenotation<NC> s4 = CyclicityDenotation.nccIfVarEqNull(
                "temp", CyclicityDenotation.nccEmpty(), elseBranch);

        AbstractDenotation<NC> s5 = CyclicityDenotation.nccFieldAssign(
                "out", "subscriber",
                CyclicityDenotation.nceVar("sub", "res"),
                true, shAfterCall, ncTau, domTau);

        return CyclicityDenotation.seq(s1, s2, s3, s4, s5);
    }
}
