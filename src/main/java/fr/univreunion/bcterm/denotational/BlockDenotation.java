package fr.univreunion.bcterm.denotational;

import java.util.ArrayList;
import java.util.List;

/**
 * Block-level denotation: sequential composition (";") of per-instruction
 * denotations and lub at join points.
 *
 * <p>Fig 4 of Secci &amp; Spoto SAS 2005 (commands), Fig 5 of Rossignoli &amp;
 * Spoto VMCAI 2006 (commands), and Def 37 of Spoto-Mesnard-Payet TOPLAS 2010
 * (per-bytecode) all define sequencing by function composition. This class
 * provides the two combinators on top of {@link AbstractDenotation}:
 * <ul>
 *   <li>{@code seq(f, g)(in) = g(f(in))} — for instructions in a basic block;</li>
 *   <li>{@code merge(fs, dom)(in) = ⊔ f∈fs f(in)} — for blocks with multiple
 *       incoming edges or non-deterministic control-flow.</li>
 * </ul>
 *
 * @param <D> abstract domain carrier
 */
public final class BlockDenotation {

    private BlockDenotation() {
    }

    /** Sequential composition: applies {@code f} then {@code g}. */
    public static <D> AbstractDenotation<D> seq(AbstractDenotation<D> f, AbstractDenotation<D> g) {
        return in -> g.apply(f.apply(in));
    }

    /** Sequential composition of a list (left fold). Returns identity for an empty list. */
    public static <D> AbstractDenotation<D> seq(List<? extends AbstractDenotation<D>> denotations) {
        List<AbstractDenotation<D>> snapshot = new ArrayList<>(denotations);
        return in -> {
            D state = in;
            for (AbstractDenotation<D> step : snapshot) {
                state = step.apply(state);
            }
            return state;
        };
    }

    /** Lub of all branches: {@code merge(fs, dom)(in) = ⊔ f.apply(in)}. */
    public static <D> AbstractDenotation<D> merge(
            List<? extends AbstractDenotation<D>> branches,
            DenotationalDomain<D> dom) {
        List<AbstractDenotation<D>> snapshot = new ArrayList<>(branches);
        return in -> {
            D acc = dom.bottom();
            for (AbstractDenotation<D> branch : snapshot) {
                acc = dom.lub(acc, branch.apply(in));
            }
            return acc;
        };
    }
}
