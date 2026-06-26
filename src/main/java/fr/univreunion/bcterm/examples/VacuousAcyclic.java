package fr.univreunion.bcterm.examples;

/**
 * Audit fixture: dangling context-entry vacuous proof in the acyclic-inputs tier.
 *
 * <p>{@code drive} calls {@code work} virtually through the abstract {@code Base}.
 * Context discovery ({@code ClpPlExporter.discoverCallContexts}) records the call-site
 * context only for the STATIC resolution ({@code Base.work}, abstract — no body), while
 * ITS emission ({@code PolyItsEmitter.resolveCalleeEntries}) enumerates every concrete
 * override (CHA) and emits a clause-5 descent edge to each override's entry in the
 * call-site context. The site passes the same fresh acyclic node twice, so the derived
 * context (both args non-cyclic, receiver not, args NOT disjoint) differs from the
 * overrides' speculative maximal-acyclic context: the descent-edge targets are DANGLING
 * locations no fragment ever defines.
 *
 * <p>{@code Spin.work} diverges on EVERY input, so any "TERMINATES (acyclic inputs)"
 * for it is false: if the tier-3 probe accepts the dangling entry (an empty sub-system,
 * vacuously provable), the verdict is unsound. Expected verdicts: {@code Spin.work}
 * UNKNOWN (or NONTERMINATES), never TERMINATES — conditional or not.
 */
public class VacuousAcyclic {

    static class Node {
        Node next;
        int v;
    }

    abstract static class Base {
        abstract int work(Node a, Node b);
    }

    static final class Fast extends Base {
        @Override
        int work(Node a, Node b) {
            return a == null ? 0 : a.v;
        }
    }

    static final class Spin extends Base {
        @Override
        int work(Node a, Node b) {
            int x = 0;
            while (true) {
                x++;
                if (x > 10) x = 0;
            }
        }
    }

    static int drive(Base impl) {
        Node fresh = new Node();
        return impl.work(fresh, fresh);
    }

    public static void main(String[] args) {
        Base b = args.length > 0 ? new Fast() : new Spin();
        drive(b);
    }
}
