// Faithful reconstruction of the TOPLAS 2010 (Spoto-Mesnard-Payet) Figure 16
// program "Factorial". Algorithm-faithful (the original binary is not publicly
// archived). Recursive integer factorial: terminates because n decreases toward
// the n<=1 base case.
public class Factorial {
    static int fact(int n) {
        if (n <= 1) return 1;
        return n * fact(n - 1);
    }
    public static void main(String[] args) {
        fact(10);
    }
}
