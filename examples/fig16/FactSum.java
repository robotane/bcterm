// Faithful reconstruction of TOPLAS 2010 Figure 16 program "FactSum":
// sum of factorials 1! + 2! + ... + n!. An outer down-counter (n) over an inner
// numerical factorial loop. Both loops terminate.
public class FactSum {
    static int fact(int n) {
        int r = 1;
        while (n > 1) { r = r * n; n = n - 1; }
        return r;
    }
    static int factSum(int n) {
        int s = 0;
        while (n > 0) { s = s + fact(n); n = n - 1; }
        return s;
    }
    public static void main(String[] args) {
        factSum(10);
    }
}
