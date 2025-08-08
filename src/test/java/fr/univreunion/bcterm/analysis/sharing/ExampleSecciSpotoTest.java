package fr.univreunion.bcterm.analysis.sharing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;

import fr.univreunion.bcterm.denotational.AbstractDenotation;
import fr.univreunion.bcterm.denotational.Interpretation;
import fr.univreunion.bcterm.program.ClassHierarchy;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Validates Example 29 / 31 / 35 of Secci &amp; Spoto SAS 2005 (pp. 11-15).
 *
 * <p>The program is the {@code StudentList.clone()} method of Figure 1.
 * We trace sh_1 through sh_5, verify each against the paper's table, and
 * confirm that the interpretation of Example 24/35 is a fixed point of the
 * transformer of Definition 33.
 */
public class ExampleSecciSpotoTest {

    // -----------------------------------------------------------------------
    // Hierarchy: Object < Person < Student; Object < Car; Object < StudentList
    //   F(StudentList) = {head: Student, tail: StudentList}
    // -----------------------------------------------------------------------
    private ClassHierarchy hierarchy;

    // τ = scope(clone) = {out: StudentList, this: StudentList, ttail: StudentList}
    private TypeEnvironment tau;

    // SV_τ for scope(clone)
    private SVtau sv;

    // SV for τ + res:Student  (used in SE[this.head])
    private SVtau svWithResStudent;

    // SV for τ + res:StudentList  (used in SE[this.tail] and SE[ttail.clone()])
    private SVtau svWithResSL;

    // The domain
    private SharingDomain dom;

    // Fixed interpretation I from Example 24 / 35:
    //   I(clone)({(this,this)}) = {(out,out)}
    //   I(clone)(∅)             = ∅   (or any sh without (this,this))
    private Interpretation<Sh> I;

    @Before
    public void setUp() {
        hierarchy = ClassHierarchy.builder()
            .addClass("Object", null)
            .addClass("Person", "Object")
            .addClass("Student", "Person")
            .addClass("Car", "Object")
            .addClass("StudentList", "Object")
            .addRefField("StudentList", "head", "Student")
            .addRefField("StudentList", "tail", "StudentList")
            .build();

        // scope(clone) = {out, this, ttail} all of type StudentList
        Map<String, String> scopeTypes = new LinkedHashMap<String, String>();
        scopeTypes.put("out",   "StudentList");
        scopeTypes.put("this",  "StudentList");
        scopeTypes.put("ttail", "StudentList");
        tau = TypeEnvironment.of(3, 0, scopeTypes);
        sv  = new SVtau(tau, hierarchy);
        dom = new SharingDomain(sv);

        // τ extended with res:Student (for SE[this.head])
        Map<String, String> withResStudent = new LinkedHashMap<String, String>(scopeTypes);
        withResStudent.put("res", "Student");
        svWithResStudent = new SVtau(TypeEnvironment.of(4, 0, withResStudent), hierarchy);

        // τ extended with res:StudentList (for SE[this.tail] and SE[ttail.clone()])
        Map<String, String> withResSL = new LinkedHashMap<String, String>(scopeTypes);
        withResSL.put("res", "StudentList");
        svWithResSL = new SVtau(TypeEnvironment.of(4, 0, withResSL), hierarchy);

        // I from Example 24 / 35: I(StudentList.clone)
        //   maps {(this,this)} → {(out,out)}, anything else → {(out,out)} if (this,this)∈sh
        final AbstractDenotation<Sh> cloneDenot = sh -> {
            if (!sh.contains("this", "this")) return Sh.empty();
            return Sh.pair("out", "out");
        };
        Map<String, AbstractDenotation<Sh>> table = new LinkedHashMap<String, AbstractDenotation<Sh>>();
        // The key format used by seCall is "ClassName.methodName(sig)"
        table.put("StudentList.clone()", cloneDenot);
        // Also register without signature for the simplified test
        table.put("StudentList.clone", cloneDenot);
        I = Interpretation.of(table);
    }

    // -----------------------------------------------------------------------
    // Helpers to build SharingPair sets
    // -----------------------------------------------------------------------

    private static Sh sh(String... pairs) {
        SharingPair[] ps = new SharingPair[pairs.length / 2];
        for (int i = 0; i < pairs.length; i += 2) {
            ps[i / 2] = new SharingPair(pairs[i], pairs[i + 1]);
        }
        return Sh.of(ps);
    }

    // -----------------------------------------------------------------------
    // Example 17: SV_τ for τ of Figure 2
    // -----------------------------------------------------------------------

    @Test
    public void testSVtau_Example17() {
        // From Example 17: c can only share with c; all other vars share with each other
        // τ as in Figure 2: {c:Car, sl1:StudentList, sl2:StudentList, p:Person, s1:Student, s2:Student}
        Map<String, String> fig2Types = new LinkedHashMap<String, String>();
        fig2Types.put("c",   "Car");
        fig2Types.put("sl1", "StudentList");
        fig2Types.put("sl2", "StudentList");
        fig2Types.put("p",   "Person");
        fig2Types.put("s1",  "Student");
        fig2Types.put("s2",  "Student");
        TypeEnvironment tauFig2 = TypeEnvironment.of(6, 0, fig2Types);
        SVtau svFig2 = new SVtau(tauFig2, hierarchy);

        // c can share only with c (Car ↔ Car; Car has no fields reachable to StudentList etc.)
        assertTrue("(c,c) ∈ SV_τ", svFig2.contains("c", "c"));
        assertTrue("(sl1,sl2) ∈ SV_τ", svFig2.contains("sl1", "sl2"));
        assertTrue("(sl1,p) ∈ SV_τ", svFig2.contains("sl1", "p"));
        assertTrue("(sl1,s1) ∈ SV_τ", svFig2.contains("sl1", "s1"));
        // Car cannot share with StudentList/Person/Student (Example 17)
        assertTrue("(c,sl1) ∉ SV_τ", !svFig2.contains("c", "sl1"));
        assertTrue("(c,sl2) ∉ SV_τ", !svFig2.contains("c", "sl2"));
        assertTrue("(c,p)   ∉ SV_τ", !svFig2.contains("c", "p"));
        assertTrue("(c,s1)  ∉ SV_τ", !svFig2.contains("c", "s1"));
    }

    // -----------------------------------------------------------------------
    // Example 29 / 31: step-by-step analysis of StudentList.clone()
    // -----------------------------------------------------------------------

    @Test
    public void testExample29_sh1() {
        // sh_1 = {(this,this)} — initial state: only this is non-null
        Sh sh1 = sh("this", "this");
        assertEquals(sh("this", "this"), sh1);
    }

    @Test
    public void testExample29_sh2() {
        // out := new StudentList
        // SE[new StudentList](sh_1) adds (res,res); setVar removes old out (absent) and renames res→out
        Sh sh1 = sh("this", "this");
        AbstractDenotation<Sh> step = SharingDenotation.scAssign("out",
                SharingDenotation.seNew("res", svWithResSL));
        Sh sh2 = step.apply(sh1);
        // Expected: {(out,out),(this,this)}
        assertEquals(sh("out", "out", "this", "this"), sh2);
    }

    @Test
    public void testExample29_se_thisHead() {
        // SE[this.head](sh_2) — Example 29, Fig 3
        // Expected: {(out,out),(this,this),(this,res),(res,res)}
        Sh sh2 = sh("out", "out", "this", "this");
        AbstractDenotation<Sh> seThisHead = SharingDenotation.seField("this", "res", svWithResStudent);
        Sh shExpr = seThisHead.apply(sh2);
        Sh expected = sh("out", "out", "this", "this", "this", "res", "res", "res");
        assertEquals(expected, shExpr);
    }

    @Test
    public void testExample29_sh3() {
        // out.head := this.head
        // SC[out.head := this.head](sh_2)
        Sh sh2 = sh("out", "out", "this", "this");
        AbstractDenotation<Sh> step = SharingDenotation.scFieldAssign("out",
                SharingDenotation.seField("this", "res", svWithResStudent),
                svWithResStudent, sv);
        Sh sh3 = step.apply(sh2);
        // Expected from Example 29/31: {(out,out),(this,out),(this,this)}
        Sh expected = sh("out", "out", "this", "out", "this", "this");
        assertEquals(expected, sh3);
    }

    @Test
    public void testExample29_sh4() {
        // ttail := this.tail
        // SC[ttail := this.tail](sh_3)
        Sh sh3 = sh("out", "out", "this", "out", "this", "this");
        AbstractDenotation<Sh> step = SharingDenotation.scAssign("ttail",
                SharingDenotation.seField("this", "res", svWithResSL));
        Sh sh4 = step.apply(sh3);
        // SE[this.tail](sh_3): (this,this)∈sh_3 → sh_3 ∪ {(this,res)} ∪ (sh_3[this↦res] ∩ svWithResSL)
        // sh_3[this↦res] = {(out,out),(res,out),(res,res)} ∩ svWithResSL
        //   (res has type StudentList — shares with out,this,ttail,res)
        // sh_3 ∪ {(this,res)} ∪ {(out,out),(res,out),(res,res)} = {(out,out),(this,out),(this,this),(this,res),(out,res),(res,res)}
        // setVar^ttail: remove ttail (absent), rename res→ttail
        //   → {(out,out),(this,out),(this,this),(this,ttail),(out,ttail),(ttail,ttail)}
        // Expected from Example 29/31: sh_4 = {(out,out),(this,out),(this,this),(ttail,out),(ttail,this),(ttail,ttail)}
        Sh expected = sh(
            "out",   "out",
            "this",  "out",
            "this",  "this",
            "ttail", "out",
            "ttail", "this",
            "ttail", "ttail"
        );
        assertEquals(expected, sh4);
    }

    @Test
    public void testExample29_sh5() {
        // if (ttail = null) then {} else out.tail := ttail.clone()
        // SC[if ttail=null then {} else out.tail:=ttail.clone()](sh_4)
        Sh sh4 = sh(
            "out",   "out",
            "this",  "out",
            "this",  "this",
            "ttail", "out",
            "ttail", "this",
            "ttail", "ttail"
        );

        // Then-branch: identity (empty body)
        AbstractDenotation<Sh> thenBranch = shIn -> shIn;

        // Else-branch: out.tail := ttail.clone()
        List<String> noParams = Collections.emptyList();
        AbstractDenotation<Sh> seClone = SharingDenotation.seCall(
                "ttail", noParams, "res",
                "clone()", I,
                Arrays.asList("StudentList"),
                sv);
        AbstractDenotation<Sh> elseBranch = SharingDenotation.scFieldAssign(
                "out", seClone, svWithResSL, sv);

        AbstractDenotation<Sh> ifStep = SharingDenotation.scIfVarEqNull(
                "ttail", thenBranch, elseBranch, dom);

        Sh sh5 = ifStep.apply(sh4);
        // From Example 31: sh_5 = sh_4
        assertEquals(sh4, sh5);
    }

    // -----------------------------------------------------------------------
    // Example 35: I is a fixed point of the transformer of Def 33
    // -----------------------------------------------------------------------

    @Test
    public void testExample35_fixpoint() {
        // Verify: applying the clone body to sh_1 = {(this,this)} gives
        // a result whose |_{out} equals I(clone)({(this,this)}) = {(out,out)}.
        Sh sh1 = sh("this", "this");

        // Build the full body denotation (Def 33):
        // Step 1: out := new StudentList
        AbstractDenotation<Sh> s1 = SharingDenotation.scAssign("out",
                SharingDenotation.seNew("res", svWithResSL));
        // Step 2: out.head := this.head
        AbstractDenotation<Sh> s2 = SharingDenotation.scFieldAssign("out",
                SharingDenotation.seField("this", "res", svWithResStudent),
                svWithResStudent, sv);
        // Step 3: ttail := this.tail
        AbstractDenotation<Sh> s3 = SharingDenotation.scAssign("ttail",
                SharingDenotation.seField("this", "res", svWithResSL));
        // Step 4: if ttail=null then {} else out.tail := ttail.clone()
        AbstractDenotation<Sh> thenBranch = shIn -> shIn;
        List<String> noParams = Collections.emptyList();
        AbstractDenotation<Sh> seClone = SharingDenotation.seCall(
                "ttail", noParams, "res",
                "clone()", I,
                Arrays.asList("StudentList"),
                sv);
        AbstractDenotation<Sh> elseBranch = SharingDenotation.scFieldAssign(
                "out", seClone, svWithResSL, sv);
        AbstractDenotation<Sh> s4 = SharingDenotation.scIfVarEqNull(
                "ttail", thenBranch, elseBranch, dom);

        // Full body: compose s1; s2; s3; s4
        AbstractDenotation<Sh> body = SharingDenotation.seq(s1, s2, s3, s4);

        // Run with sh_init = {(this,this)} (only this is in scope as non-null)
        Sh shResult = body.apply(sh1);

        // Restrict to {out} (= output(clone))
        java.util.Set<String> outVars = Collections.singleton("out");
        Sh shOut = shResult.restrict(outVars);

        // Expected: {(out,out)} = I(clone)({(this,this)})
        assertEquals(sh("out", "out"), shOut);
    }

    // -----------------------------------------------------------------------
    // Example 19: membership check for Sh_τ invariant
    // -----------------------------------------------------------------------

    @Test
    public void testExample19_shInvariant() {
        // Example 19: {(sl1,sl2),(sl1,sl1)} ∉ Sh_τ since (sl1,sl2) is present but (sl2,sl2) is not.
        // The Def 18 invariant requires: for every (v1,v2) ∈ sh, also (v1,v1) ∈ sh and (v2,v2) ∈ sh.
        Sh sh2candidate = sh("sl1", "sl2", "sl1", "sl1");

        boolean invariantHolds = true;
        for (SharingPair p : sh2candidate.getPairs()) {
            if (!sh2candidate.contains(p.a, p.a) || !sh2candidate.contains(p.b, p.b)) {
                invariantHolds = false;
                break;
            }
        }
        assertTrue("sh_2 candidate must violate Def 18 invariant (sl2,sl2 missing)",
                !invariantHolds);

        // sh_3 = {(sl1,sl2),(sl1,sl1),(sl2,sl2)} does satisfy the invariant
        Sh sh3candidate = sh("sl1", "sl2", "sl1", "sl1", "sl2", "sl2");
        boolean invariant3Holds = true;
        for (SharingPair p : sh3candidate.getPairs()) {
            if (!sh3candidate.contains(p.a, p.a) || !sh3candidate.contains(p.b, p.b)) {
                invariant3Holds = false;
                break;
            }
        }
        assertTrue("sh_3 candidate must satisfy Def 18 invariant", invariant3Holds);
    }
}
