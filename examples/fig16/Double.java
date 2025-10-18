// Faithful reconstruction of TOPLAS 2010 Figure 16 program "Double":
// a geometric loop that doubles a counter until it reaches a bound. Terminates;
// exercises the multiplication-by-constant path-length denotation.
public class Double {
    static int dbl(int n) {
        int i = 1;
        while (i < n) { i = i * 2; }
        return i;
    }
    public static void main(String[] args) {
        dbl(100);
    }
}
