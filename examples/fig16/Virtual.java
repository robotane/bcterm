// Faithful reconstruction of TOPLAS 2010 Figure 16 program "Virtual":
// a loop over an array of shapes, summing a value obtained through a VIRTUAL call
// with several receiver classes. Terminates by the array-length bound. Exercises
// the multi-target dispatch the resolver still approximates with a single target
// (a known gap) plus arraylength/aaload.
public class Virtual {
    abstract static class Shape {
        abstract int sides();
    }
    static class Triangle extends Shape {
        int sides() { return 3; }
    }
    static class Quad extends Shape {
        int sides() { return 4; }
    }
    static int total(Shape[] shapes) {
        int s = 0;
        for (int i = 0; i < shapes.length; i++) {
            s = s + shapes[i].sides();
        }
        return s;
    }
    public static void main(String[] args) {
        total(new Shape[] { new Triangle(), new Quad() });
    }
}
