// Faithful reconstruction of TOPLAS 2010 Figure 16 program "Numerical3":
// the subtractive Euclid GCD. Terminates because x + y strictly decreases each
// iteration (a multiphase / two-counter numerical argument).
public class Numerical3 {
    static int gcd(int x, int y) {
        while (x != y) {
            if (x > y) x = x - y;
            else y = y - x;
        }
        return x;
    }
    public static void main(String[] args) {
        gcd(48, 36);
    }
}
