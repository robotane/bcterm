package fr.univreunion.bcterm.bytecode;

/**
 * {@code add} — integer addition of the two topmost stack values.
 *
 * <p>Spoto-Mesnard-Payet TOPLAS 2010 Def 1, p.10: arithmetic bytecodes
 * {@code add}, {@code sub}, {@code mul}, {@code div} are treated uniformly;
 * only their abstract effect on the path-length polyhedron differs (see
 * Def 37). Aliasing handles them uniformly under rule #10 of Fig 4
 * (Nikolić &amp; Spoto ICTAC 2012).
 */
public final class AddInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "add";
    }
}
