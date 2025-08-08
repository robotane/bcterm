package fr.univreunion.bcterm.examples;

public class AliasingCall {

    public void process(Object a, Object b) {
        Object self = this;
        Object x = a;
        Object y = b;
    }

    public static void main(String[] args) {
        Object shared = new Object();
        Object alias  = shared;
        AliasingCall ac = new AliasingCall();
        ac.process(shared, alias);
    }
}
