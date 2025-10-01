package fr.univreunion.bcterm.its;

import java.util.Collections;
import java.util.List;

/**
 * A transition {@code source --[guard]--> target} of an
 * {@link IntegerTransitionSystem}, with an integer {@link #cost()}.
 *
 * <p>The {@link #constraints()} are linear relations over the source variables
 * (the source location's formal args, e.g. {@code LI0}) and the target
 * variables (the target location's formal args). A backend reads them as the
 * guard plus the update: e.g. {@code -LI2 + LO2 + 1 = 0} means the target's
 * argument bound to {@code LO2} equals {@code LI2 - 1}.
 *
 * <p>A transition can be flagged {@link #isSupported() unsupported} when the
 * originating CLP(PL) clause cannot be faithfully expressed as a single
 * source→target step (e.g. a method call with a continuation body atom). The
 * ITS keeps it as an explicit marker so termination backends stay sound by
 * returning UNKNOWN rather than silently dropping it.
 */
public final class ItsTransition {

    private final ItsLocation source;
    private final ItsLocation target;
    private final List<ItsLinearConstraint> constraints;
    private final int cost;
    private final boolean supported;

    public ItsTransition(ItsLocation source, ItsLocation target,
                         List<ItsLinearConstraint> constraints, int cost, boolean supported) {
        this.source = source;
        this.target = target;
        this.constraints = Collections.unmodifiableList(constraints);
        this.cost = cost;
        this.supported = supported;
    }

    /** A supported, unit-cost transition (the common case). */
    public ItsTransition(ItsLocation source, ItsLocation target,
                         List<ItsLinearConstraint> constraints) {
        this(source, target, constraints, 1, true);
    }

    public ItsLocation source() { return source; }
    public ItsLocation target() { return target; }
    public List<ItsLinearConstraint> constraints() { return constraints; }
    public int cost() { return cost; }

    /** False when the source clause could not be faithfully modelled (see class doc). */
    public boolean isSupported() { return supported; }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(source.name()).append('(').append(String.join(", ", source.variables())).append(')');
        sb.append(" -> ");
        sb.append(target.name()).append('(').append(String.join(", ", target.variables())).append(')');
        if (cost != 1) sb.append("  [cost=").append(cost).append(']');
        if (!supported) sb.append("  [UNSUPPORTED]");
        if (!constraints.isEmpty()) {
            sb.append("\n    { ");
            for (int i = 0; i < constraints.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(constraints.get(i));
            }
            sb.append(" }");
        }
        return sb.toString();
    }
}
