package fr.univreunion.bcterm.examples;

/**
 * Example 5 of Spoto-Mesnard-Payet TOPLAS 2010 (Figure 3): an integer loop whose
 * body contains a {@code try/catch}. A {@code putfield} inside the {@code try}
 * might throw a {@code NullPointerException}; the handler catches it and
 * re-enters the loop <em>without</em> advancing the counter ({@code i += 2}).
 *
 * <p>Article result: {@code main_exc} TERMINATES, but proving it requires a
 * null-pointer analysis to discover that the {@code putfield} receiver
 * ({@code e = new Exc()}) is never null, so the {@code catch} edge can be pruned.
 * <em>Without</em> that pruning there is an apparent infinite loop through the
 * handler (the counter never advances on the exceptional path) and termination is
 * soundly reported UNKNOWN — exactly the situation the article describes.
 */
public class Exc {

    int f;

    public static void main_exc(String[] args) {
        Exc e = new Exc();
        int i = 0;
        while (i < 20) {
            try {
                if (i < 10) {
                    e.f = 5;            // putfield — may throw NPE (here: never, e != null)
                }
            } catch (NullPointerException ex) {
                continue;               // re-enter the loop WITHOUT executing i += 2
            }
            i += 2;
        }
    }
}
