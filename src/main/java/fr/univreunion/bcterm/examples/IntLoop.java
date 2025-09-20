package fr.univreunion.bcterm.examples;

/**
 * Integer-counter loops — exercise the {@code iinc} update (Def 37
 * {@code lo_i = li_i + c}). Without {@code iinc} wired in the importer the
 * counter was modelled as constant, so these loops could not be ranked.
 */
public class IntLoop {

    /** Up-counter: {@code for (i = 0; i < n; i++)} — iinc(i, +1). */
    public static void main_count_up(String[] args) {
        int n = 10;
        int sum = 0;
        for (int i = 0; i < n; i++) {
            sum = sum + i;
        }
    }

    /** Down-counter: {@code for (i = n; i > 0; i--)} — iinc(i, -1). */
    public static void main_count_down(String[] args) {
        int sum = 0;
        for (int i = 10; i > 0; i--) {
            sum = sum + i;
        }
    }
}
