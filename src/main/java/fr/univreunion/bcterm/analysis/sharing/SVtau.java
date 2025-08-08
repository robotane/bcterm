package fr.univreunion.bcterm.analysis.sharing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import fr.univreunion.bcterm.program.ClassHierarchy;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * SV_τ — the set of variable pairs {v, w} that can possibly share at
 * run-time given the static types in τ.
 *
 * <p>Def 16 of Secci &amp; Spoto SAS 2005, p.9:
 * <blockquote>
 *   C_τ(v) = ∪{C_τ^i(v) | i ≥ 0}, where C_τ^0(v) = ↓τ(v) and
 *   C_τ^{i+1}(v) = ↓(∪{rng(F(κ)) | κ ∈ C_τ^i(v)}).
 *   SV_τ = {(v1,v2) ∈ dom(τ)×dom(τ) | C_τ(v1) ∩ C_τ(v2) ≠ ∅}.
 * </blockquote>
 *
 * <p>The downward closure ↓κ accounts for (checked) casts: if a class is
 * reachable, all its subclasses are too (note below Def 16).
 */
public final class SVtau {

    private final Set<SharingPair> pairs;

    /** Def 16 of Secci &amp; Spoto SAS 2005, p.9. */
    public SVtau(TypeEnvironment tau, ClassHierarchy hierarchy) {
        Set<SharingPair> ps = new LinkedHashSet<SharingPair>();
        List<String> vars = new ArrayList<String>();
        for (String v : tau.domain()) vars.add(v);

        for (int i = 0; i < vars.size(); i++) {
            String v1 = vars.get(i);
            Set<String> c1 = hierarchy.reachableClasses(tau.typeOf(v1));
            if (c1.isEmpty()) continue;
            for (int j = i; j < vars.size(); j++) {
                String v2 = vars.get(j);
                Set<String> c2 = hierarchy.reachableClasses(tau.typeOf(v2));
                if (c2.isEmpty()) continue;
                if (!disjoint(c1, c2)) {
                    ps.add(new SharingPair(v1, v2));
                }
            }
        }
        this.pairs = Collections.unmodifiableSet(ps);
    }

    /** Returns true iff (v1, v2) ∈ SV_τ. */
    public boolean contains(String v1, String v2) {
        return pairs.contains(new SharingPair(v1, v2));
    }

    /** Returns true iff (v, v) ∈ SV_τ, i.e. v has a reference type. */
    public boolean isSharable(String v) {
        return contains(v, v);
    }

    public Set<SharingPair> getPairs() {
        return pairs;
    }

    private static boolean disjoint(Set<String> a, Set<String> b) {
        for (String s : a) {
            if (b.contains(s)) return false;
        }
        return true;
    }
}
