package fr.univreunion.bcterm.analysis.typing;

import junit.framework.TestCase;

public class TypeAnalysisTest extends TestCase {

    public void testPrimitiveTypesAreNonCyclic() {
        assertTrue(TypeAnalysis.isNonCyclic("int"));
        assertTrue(TypeAnalysis.isNonCyclic("boolean"));
        assertTrue(TypeAnalysis.isNonCyclic("byte"));
        assertTrue(TypeAnalysis.isNonCyclic("char"));
        assertTrue(TypeAnalysis.isNonCyclic("short"));
        assertTrue(TypeAnalysis.isNonCyclic("long"));
        assertTrue(TypeAnalysis.isNonCyclic("float"));
        assertTrue(TypeAnalysis.isNonCyclic("double"));
        assertTrue(TypeAnalysis.isNonCyclic("void"));
    }

    public void testStringIsNonCyclic() {
        assertTrue(TypeAnalysis.isNonCyclic("String"));
        assertTrue(TypeAnalysis.isNonCyclic("java.lang.String"));
    }

    public void testPrimSentinelIsNonCyclic() {
        assertTrue(TypeAnalysis.isNonCyclic("prim"));
    }

    public void testReferenceTypesArePossiblyCyclic() {
        assertFalse(TypeAnalysis.isNonCyclic("Sharing"));
        assertFalse(TypeAnalysis.isNonCyclic("Node"));
        assertFalse(TypeAnalysis.isNonCyclic("Object"));
        assertFalse(TypeAnalysis.isNonCyclic("String[]"));
    }

    public void testNullIsConservativelyPossiblyCyclic() {
        assertFalse(TypeAnalysis.isNonCyclic(null));
    }

    // --- canShare (SV_τ) ---

    public void testTwoReferenceTypesCanShare() {
        assertTrue(TypeAnalysis.canShare("Sharing", "Sharing"));
        assertTrue(TypeAnalysis.canShare("Sharing", "Node"));
        assertTrue(TypeAnalysis.canShare("String", "Object"));
    }

    public void testPrimitiveCannotShareWithAnything() {
        assertFalse(TypeAnalysis.canShare("int", "int"));
        assertFalse(TypeAnalysis.canShare("int", "Sharing"));
        assertFalse(TypeAnalysis.canShare("Sharing", "boolean"));
        assertFalse(TypeAnalysis.canShare("prim", "prim"));
    }

    public void testNullTypeIsConservativelyCanShare() {
        // Unknown type → assume it might share (conservative over-approximation)
        assertTrue(TypeAnalysis.canShare(null, "Sharing"));
        assertTrue(TypeAnalysis.canShare("Sharing", null));
        assertTrue(TypeAnalysis.canShare(null, null));
    }
}
