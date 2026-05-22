package fr.univreunion.bcterm.examples;

/**
 * Methods that return a reference whose path length is then traversed by the
 * caller. They exercise the return-value threading of the CLP(PL) export: a
 * value-returning method threads its result's path length as a trailing output
 * (RET), bound at exit blocks to the returned value, so a caller that walks the
 * result can be ranked.
 *
 * <p>{@code getTail} is non-recursive, so its polyhedral exit block captures the
 * exact bound RET &lt;= len(this) - 1; {@code useGetTail} traverses that result and
 * terminates. {@code lastTail} is the simple recursive traversal.
 */
public class ReturnValueCases {
    public ReturnValueCases tail;

    public ReturnValueCases(ReturnValueCases tail) { this.tail = tail; }

    public ReturnValueCases lastTail() {
        if (tail == null) return this;
        return tail.lastTail();
    }

    public ReturnValueCases getTail() { return tail; }

    /** Traverses the result of a (non-recursive) value-returning call. */
    public void useGetTail() {
        getTail().lastTail();
    }

    public static void main_use_get_tail(String[] args) {
        ReturnValueCases r = new ReturnValueCases(
                new ReturnValueCases(new ReturnValueCases(null)));
        r.useGetTail();
    }

    public static void main_last_tail(String[] args) {
        ReturnValueCases r = new ReturnValueCases(
                new ReturnValueCases(new ReturnValueCases(null)));
        r.lastTail();
    }
}
