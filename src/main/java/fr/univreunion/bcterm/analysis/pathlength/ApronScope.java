package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayDeque;
import java.util.ArrayList;

import apron.Abstract1;

/**
 * Thread-local arena for deterministic disposal of transient Apron polyhedra.
 *
 * <p>Apron's binding frees a polyhedron's native (off-heap) backing only when the
 * JVM GC eventually enqueues its wrapper for the Cleaner (the binding exposes a
 * {@code dispose()} but does not call it on the intermediate {@code *Copy} results
 * it produces). At whole-jar scale the composite path-length builders
 * ({@link ExtendPL#of}, the {@code seqCompose} chains, the projections) each
 * allocate several intermediate {@link Abstract1} per call that become unreachable
 * the moment the call returns; their native backing then outruns reclamation and
 * floods RSS by gigabytes (see {@code PLPolyhedron.LOCALS_TRACKED} for the
 * complementary dimensionality cap).
 *
 * <p>A scope records every <em>owned</em> intermediate created within it (via
 * {@link #track}); when it is {@linkplain #closeKeeping closed} it disposes them
 * all except a single survivor (the result that escapes the scope). Disposal is
 * synchronous in C, so peak native RSS stays bounded by the live working set, not
 * by GC timing.
 *
 * <p><b>Safety.</b> Only register values this code freshly created and owns — never
 * an input/shared {@code abs} (e.g. {@code pl.abs}). Apron's {@code *Copy} ops
 * always allocate fresh native memory, so two distinct {@code Abstract1} objects
 * never share backing; excluding the survivor <em>by identity</em> therefore frees
 * exactly the dead intermediates and never the survivor's live backing.
 * {@code dispose()} is idempotent in the patched binding, so a double free (e.g. a
 * value tracked twice) is harmless. Scopes nest: closing an inner scope hands its
 * survivor to the enclosing scope, so the survivor of a nested builder is still
 * freed by the outer scope once it too becomes dead.
 *
 * <p>Usage (the explicit {@link #closeKeeping} sets {@code closed}, so the
 * try-with-resources auto-{@link #close} is then a no-op; on an exception the
 * auto-close instead disposes every tracked intermediate, since no survivor was
 * produced):
 * <pre>{@code
 * try (ApronScope sc = ApronScope.open()) {
 *     Abstract1 a = ApronScope.track(input.renameCopy(...));   // owned intermediate
 *     ...
 *     Abstract1 r = ApronScope.track(a.changeEnvironmentCopy(...));
 *     PLPolyhedron result = new PLPolyhedron(..., r);
 *     sc.closeKeeping(result);
 *     return result;
 * }
 * }</pre>
 */
public final class ApronScope implements AutoCloseable {

    private static final ThreadLocal<ArrayDeque<ApronScope>> STACK =
            ThreadLocal.withInitial(ArrayDeque::new);

    private final ArrayList<Abstract1> tracked = new ArrayList<Abstract1>();
    private boolean closed;

    private ApronScope() {}

    /** Opens a new scope on the current thread (innermost). Use in try-with-resources. */
    public static ApronScope open() {
        ApronScope s = new ApronScope();
        STACK.get().push(s);
        return s;
    }

    /**
     * Registers {@code a} as an owned transient of the innermost open scope and
     * returns it (for chaining). A no-op outside any scope, so instrumented call
     * sites remain correct when invoked without an enclosing scope.
     */
    public static Abstract1 track(Abstract1 a) {
        ApronScope s = STACK.get().peek();
        if (s != null && a != null) s.tracked.add(a);
        return a;
    }

    /**
     * Disposes every tracked transient except {@code survivor}'s native backing,
     * then closes this scope. The survivor is handed to the enclosing scope (if
     * any) so it is freed in turn once that scope is dead.
     */
    public void closeKeeping(PLPolyhedron survivor) {
        close(survivor != null ? survivor.abs : null);
    }

    /** Auto-close: with no survivor, disposes every tracked transient (exception path). */
    @Override
    public void close() {
        close(null);
    }

    private void close(Abstract1 keep) {
        if (closed) return;
        closed = true;
        STACK.get().remove(this);   // robust to non-strict-LIFO close
        for (Abstract1 a : tracked) {
            if (a != keep) a.dispose();
        }
        tracked.clear();
        if (keep != null) track(keep);   // reparent survivor to the enclosing scope
    }
}
