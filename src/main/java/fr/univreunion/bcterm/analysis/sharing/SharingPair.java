package fr.univreunion.bcterm.analysis.sharing;

import java.util.Objects;

/**
 * An unordered pair {v, w} of variable names, the element type of {@link Sh}.
 *
 * <p>Pairs are symmetric: {v, w} = {w, v}. Canonical ordering on the string
 * components ensures that equals/hashCode work correctly.
 */
public final class SharingPair {

    public final String a;
    public final String b;

    public SharingPair(String a, String b) {
        if (a.compareTo(b) <= 0) {
            this.a = a;
            this.b = b;
        } else {
            this.a = b;
            this.b = a;
        }
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof SharingPair)) return false;
        SharingPair that = (SharingPair) o;
        return this.a.equals(that.a) && this.b.equals(that.b);
    }

    @Override
    public int hashCode() {
        return Objects.hash(a, b);
    }

    @Override
    public String toString() {
        return "(" + a + "," + b + ")";
    }
}
