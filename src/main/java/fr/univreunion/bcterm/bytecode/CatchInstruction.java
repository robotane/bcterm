package fr.univreunion.bcterm.bytecode;

/**
 * {@code catch} — the entry point of an exception handler.
 *
 * <p>Spoto-Mesnard-Payet TOPLAS 2010 §5 ("Dealing with Exceptions"):
 * {@code catch q = λ⟨σn, σe⟩. ⟨σe, undefined⟩} — it switches to the exceptional
 * state and discards the normal state. The exceptional state has a stack of a
 * <em>single</em> element (a pointer to the caught exception object) and the
 * locals preserved from the throw point.
 *
 * <p>This pseudo-instruction is prepended by the importer to every handler block.
 * Its path-length denotation realises the article's exceptional-state shape:
 * clear the incoming operand stack and push one fresh reference (the exception,
 * path-length {@code ≥ 0}), keeping the locals unchanged. That resets the
 * abstract stack to depth 1 regardless of where in the {@code try} region the
 * exception was thrown — mirroring the aliasing analysis's {@code CatchArc}
 * (Nikolić &amp; Spoto ICTAC 2012, Fig 4 rule #7).
 */
public final class CatchInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "catch";
    }
}
