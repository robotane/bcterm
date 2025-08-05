package fr.univreunion.bcterm.examples;

/**
 * Copy of src/test/java/fr/univreunion/bcterm/fixtures/Sharing.java placed
 * under the main classpath so that ClassFileImporter can load the compiled
 * .class via the standard classloader at runtime (mirroring examples/ListFig2.java).
 *
 * Kept here only to feed SharingFromClassExample for comparison against the
 * hand-built SharingProgramExample.
 */
public class Sharing {
    public Sharing next;

    public Sharing(Sharing next) {
        this.next = next;
    }

    public void expand(Sharing next) {
        Sharing cursor = this;
        while (cursor != null) {
            next.next = new Sharing(null);
            next = next.next;
            cursor = cursor.next;
        }
    }

    public static void main_term(String[] args) {
        Sharing l1 = new Sharing(new Sharing(new Sharing(null)));
        Sharing l2 = new Sharing(new Sharing(null));
        l1.expand(l2);
    }
}
