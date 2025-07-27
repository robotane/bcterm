package fr.univreunion.bcterm.fixtures;

public class AliasingCall {

    public void process(Object a, Object b) {
        Object self = this;
        Object x = a;
        Object y = b;
    }

    public static void main(String[] args) {
        Object shared = new Object();       // one object
        Object alias  = shared;             // alias: same reference
        AliasingCall ac = new AliasingCall();
        ac.process(shared, alias);          // both args point to the same object
    }
}
