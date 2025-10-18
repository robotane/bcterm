// Faithful reconstruction of TOPLAS 2010 Figure 16 program "Ackermann".
// The Ackermann function terminates, but its proof needs a lexicographic
// argument on the pair (m, n) — a stress test for the ranking backend.
public class Ackermann {
    static int ack(int m, int n) {
        if (m == 0) return n + 1;
        if (n == 0) return ack(m - 1, 1);
        return ack(m - 1, ack(m, n - 1));
    }
    public static void main(String[] args) {
        ack(2, 2);
    }
}
