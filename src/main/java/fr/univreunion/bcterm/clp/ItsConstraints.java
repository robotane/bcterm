package fr.univreunion.bcterm.clp;

import java.util.ArrayList;
import java.util.List;

import apron.Coeff;
import apron.Lincons1;
import apron.Linterm1;
import apron.Scalar;

import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.its.ItsLinearConstraint;
import fr.univreunion.bcterm.its.ItsLinearExpression;

/**
 * Extracts {@link ItsLinearConstraint}s from a path-length {@link PLPolyhedron}.
 *
 * <p>This is the structured sibling of {@link PolyToClp}: where {@code PolyToClp}
 * renders each Apron {@link Lincons1} to Prolog text for cTI, this keeps
 * coefficients explicit so ITS backends read the relation directly. The internal
 * variable names {@code li_k/si_k/lo_k/so_k} are mapped with the caller-supplied
 * prefixes (e.g. {@code "LI"/"SI"/"LO"/"SO"}), exactly as in {@code PolyToClp}.
 *
 * <p>This is the PL&rarr;ITS bridge: it is the ONLY dependency from the ITS data
 * model onto the path-length / bytecode side, so it lives in the {@code clp}
 * (bytecode-export) package rather than in {@code its} — keeping the {@code its}
 * package (the standalone ranking solver's data model) free of any bytecode or
 * Apron-pathlength coupling.
 *
 * <p>Unlike {@code PolyToClp.emit}, this does <em>not</em> compact away
 * {@code LOk = LIk} identity equalities: those define how a transition threads
 * source values into target arguments, so the ITS must keep them. Only
 * trivially-true constraints and EQMOD/DISEQ kinds (never produced by our
 * polyhedra) are dropped.
 */
public final class ItsConstraints {

    private ItsConstraints() {}

    /** Extracts the constraints of {@code c} as ITS linear constraints. */
    public static List<ItsLinearConstraint> extract(PLPolyhedron c,
            String inLoc, String inStk, String outLoc, String outStk) {
        List<ItsLinearConstraint> out = new ArrayList<ItsLinearConstraint>();
        for (Lincons1 lc : c.toLincons()) {
            ItsLinearConstraint k = convert(lc, inLoc, inStk, outLoc, outStk);
            if (k != null) out.add(k);
        }
        return out;
    }

    private static ItsLinearConstraint convert(Lincons1 lc,
            String inLoc, String inStk, String outLoc, String outStk) {
        ItsLinearConstraint.Op op = ItsLinearConstraint.opFromApron(lc.getKind());
        if (op == null) return null;   // EQMOD / DISEQ: not produced here

        ItsLinearExpression.Builder b = new ItsLinearExpression.Builder();
        b.addConstant(scalarToLong(lc.getCst()));
        boolean anyVar = false;
        for (Linterm1 t : lc.getLinterms()) {
            long co = scalarToLong(t.getCoefficient());
            if (co == 0) continue;
            anyVar = true;
            b.addTerm(mapVar(t.getVariable().toString(), inLoc, inStk, outLoc, outStk), co);
        }
        ItsLinearExpression lhs = b.build();

        // Drop trivially-true pure-constant constraints (e.g. 0 >= 0).
        if (!anyVar && lhs.isConstant() && isTriviallyTrue(lhs.constant(), op)) return null;
        return new ItsLinearConstraint(lhs, op);
    }

    private static boolean isTriviallyTrue(long cst, ItsLinearConstraint.Op op) {
        switch (op) {
            case EQ: return cst == 0;
            case GE: return cst >= 0;
            case GT: return cst > 0;
            default: return false;
        }
    }

    /** Maps internal {@code li_k/si_k/lo_k/so_k} names to the renamed ITS names. */
    private static String mapVar(String name, String inLoc, String inStk,
                                 String outLoc, String outStk) {
        if (name.length() < 3) return name;
        String prefix = name.substring(0, 2);
        String idx = name.substring(2);
        if ("li".equals(prefix)) return inLoc + idx;
        if ("si".equals(prefix)) return inStk + idx;
        if ("lo".equals(prefix)) return outLoc + idx;
        if ("so".equals(prefix)) return outStk + idx;
        return name;
    }

    private static long scalarToLong(Coeff c) {
        if (c instanceof Scalar) {
            double[] d = new double[1];
            ((Scalar) c).toDouble(d, 0);
            return Math.round(d[0]);
        }
        return 0;
    }
}
