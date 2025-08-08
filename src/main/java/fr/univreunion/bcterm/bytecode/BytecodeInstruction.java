package fr.univreunion.bcterm.bytecode;

/**
 * Marker base for one bytecode instruction.
 *
 * In the paper-faithful pipeline an instruction is pure data: indices, types,
 * branch operands. Its abstract semantics live in the per-analysis
 * {@code *Denotation} classes (one map from instructions to denotations per
 * analysis), not on the instruction itself. The operational {@code execute}
 * method that lived on the legacy hierarchy has therefore been removed.
 *
 * Bytecode subset: Nikolić &amp; Spoto ICTAC 2012, Def 1, p.77; the
 * path-length paper's Def 1 (Spoto-Mesnard-Payet TOPLAS 2010) lists the same
 * subset extended with arithmetic and control-flow instructions.
 */
public abstract class BytecodeInstruction {
}
