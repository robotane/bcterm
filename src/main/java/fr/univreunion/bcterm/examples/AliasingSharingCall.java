package fr.univreunion.bcterm.examples;

public class AliasingSharingCall {
    public AliasingSharingCall next;

    public void process(AliasingSharingCall a, AliasingSharingCall b) {
        AliasingSharingCall c = b.next;
    }

    public static void main(String[] args) {
        AliasingSharingCall l1 = new AliasingSharingCall();
        AliasingSharingCall l2 = new AliasingSharingCall();
        l2.next = l1;
        new AliasingSharingCall().process(l1, l2.next);
    }
}
