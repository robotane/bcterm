// Faithful reconstruction of TOPLAS 2010 Figure 16 program "Numerical2":
// an up-counter bounded by a parameter. Terminates on the two-variable measure
// n - i (the harder integer-ranking case).
public class Numerical2 {
    static void loop(int n) {
        int i = 0;
        while (i < n) {
            i = i + 1;
        }
    }
    public static void main(String[] args) {
        loop(100);
    }
}
