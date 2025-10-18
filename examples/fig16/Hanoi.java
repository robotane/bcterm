// Faithful reconstruction of TOPLAS 2010 Figure 16 program "Hanoi":
// the Towers of Hanoi. Terminates because the disc count n strictly decreases on
// every recursive call.
public class Hanoi {
    static void hanoi(int n, int from, int to, int via) {
        if (n == 0) return;
        hanoi(n - 1, from, via, to);
        hanoi(n - 1, via, to, from);
    }
    public static void main(String[] args) {
        hanoi(5, 1, 3, 2);
    }
}
