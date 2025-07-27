package fr.univreunion.bcterm.fixtures;

public class AliasingSharingCall {
    public AliasingSharingCall next;

    public void process(AliasingSharingCall a, AliasingSharingCall b) {
        // BCTerm analyses aliasing + sharing; b.next is accessed
        AliasingSharingCall c = b.next;
    }

    public static void main(String[] args) {
        AliasingSharingCall l1 = new AliasingSharingCall();
        AliasingSharingCall l2 = new AliasingSharingCall();
        l2.next = l1;                              // sharing: l2.next == l1
        new AliasingSharingCall().process(l1, l2.next); // aliased: both args == l1
    }
}
