// Faithful reconstruction of TOPLAS 2010 Figure 16 program "Numerical1":
// a single integer down-counter. Terminates (x decreases, bounded below by 0).
public class Numerical1 {
    static void loop(int x) {
        while (x > 0) {
            x = x - 1;
        }
    }
    public static void main(String[] args) {
        loop(100);
    }
}
