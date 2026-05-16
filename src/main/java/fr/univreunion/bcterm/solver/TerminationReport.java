package fr.univreunion.bcterm.solver;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Grouped, human-readable termination report. A generic presentation of the per-method
 * verdicts the tool already prints on its {@code [BCTerm] … : …} lines, sorted into five
 * buckets that answer DIFFERENT questions (see {@link Bucket}). Opt-in
 * ({@code -Dbcterm.report=true}); the per-method lines are unchanged so the gate scripts
 * that parse them are unaffected.
 *
 * <p>Reporting fidelity: this layer prints only COMPUTED facts. It never fabricates a
 * non-termination witness (the tool returns UNKNOWN open-world for e.g. {@code gcd} and
 * produces no concrete diverging input), and it names a method by its bytecode descriptor
 * — source parameter names are only available when the class carries a {@code -g}
 * LocalVariableTable, so a precondition is rendered positionally ({@code arg0}, …) when it
 * is not.
 */
public final class TerminationReport {

    /**
     * The assumption under which a method's verdict holds — the report's top-level grouping.
     * <ul>
     *   <li>{@code ALWAYS} — terminates for every input (the open-world, unconditional proof);</li>
     *   <li>{@code CLOSED_WORLD} — terminates as this program calls it: the precondition in
     *       the note is DERIVED from the call sites (structural meet or numeric hull), so
     *       every call in this program satisfies it by construction. Still not a guarantee
     *       for an arbitrary caller;</li>
     *   <li>{@code PRECONDITION} — terminates under a precondition the PROOF needs (acyclic /
     *       disjoint arguments), which is NOT checked against the call sites: a call in this
     *       very program may fail to establish it, in which case that caller is not covered
     *       (and, being unproven itself, lands in MIGHT_NOT);</li>
     *   <li>{@code MIGHT_NOT} — not proven to terminate (UNKNOWN: no ranking found, sound
     *       over-approximation);</li>
     *   <li>{@code NEVER} — proven to HAVE a non-terminating run (RaTI exit-3, a verified
     *       recurrent set). This proves the method <em>can</em> diverge for some input — NOT
     *       that it diverges for every input — so the honest header is "has a non-terminating
     *       run", not "never terminates".</li>
     * </ul>
     */
    public enum Bucket {
        ALWAYS("terminates"),
        CLOSED_WORLD("terminates as called in this program"),
        PRECONDITION("terminates under an unverified precondition"),
        MIGHT_NOT("might not terminate, unproven"),
        NEVER("non-terminating, proven");

        final String header;
        Bucket(String header) { this.header = header; }
    }

    /** One reported method: its rendered signature, its bucket, and an optional note
     *  (a closed-world precondition, or the cause of a possible divergence). */
    public static final class Entry {
        final String signature;
        final Bucket bucket;
        final String note;
        public Entry(String signature, Bucket bucket, String note) {
            this.signature = signature;
            this.bucket = bucket;
            this.note = note;
        }
    }

    private TerminationReport() {}

    /** Renders the grouped report: a title, then one section per non-empty bucket (in
     *  {@link Bucket} declaration order) listing its methods, with each method's optional
     *  note rendered as a bracketed tag {@code [note]} aligned to a common column. Empty
     *  buckets are omitted entirely. */
    public static String format(String programName, int totalMethods, List<Entry> entries) {
        Map<Bucket, List<Entry>> byBucket = new EnumMap<Bucket, List<Entry>>(Bucket.class);
        for (Bucket b : Bucket.values()) byBucket.put(b, new ArrayList<Entry>());
        for (Entry e : entries) byBucket.get(e.bucket).add(e);

        // Align every "[note]" tag to one column: two spaces past the longest annotated
        // signature, so the brackets line up across all buckets (as in the report mock).
        int sigCol = 0;
        for (Entry e : entries)
            if (e.note != null && !e.note.isEmpty())
                sigCol = Math.max(sigCol, e.signature.length());
        sigCol += 2;

        StringBuilder sb = new StringBuilder();
        sb.append("Termination report — ").append(programName)
          .append(" (").append(totalMethods)
          .append(totalMethods == 1 ? " method)" : " methods)")
          .append('\n');
        sb.append("  ").append(programVerdict(byBucket, totalMethods)).append('\n');

        for (Bucket b : Bucket.values()) {
            List<Entry> es = byBucket.get(b);
            if (es.isEmpty()) continue;
            sb.append('\n').append("  ").append(b.header)
              .append(" (").append(es.size()).append(")").append('\n');
            for (Entry e : es) {
                sb.append("    ").append(e.signature);
                if (e.note != null && !e.note.isEmpty()) {
                    for (int i = e.signature.length(); i < sigCol; i++) sb.append(' ');
                    sb.append('[').append(e.note).append(']');
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /** Renders the same grouped facts as machine-readable JSON (dependency-free), for a CI
     *  or deploy gate that keys on the verdict rather than parsing the prose report. Each
     *  method carries its rendered {@code signature}, its {@code bucket} (the {@link Bucket}
     *  enum name — the stable machine field), and its optional {@code note}; the top level
     *  carries the whole-program {@code verdict} code (see {@link #programVerdictCode}), the
     *  human {@code verdictText}, the total, and per-bucket counts. Only computed facts are
     *  emitted — the same fidelity contract as {@link #format}. */
    public static String formatJson(String programName, int totalMethods, List<Entry> entries) {
        Map<Bucket, List<Entry>> byBucket = new EnumMap<Bucket, List<Entry>>(Bucket.class);
        for (Bucket b : Bucket.values()) byBucket.put(b, new ArrayList<Entry>());
        for (Entry e : entries) byBucket.get(e.bucket).add(e);

        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"program\": ").append(jsonString(programName)).append(",\n");
        sb.append("  \"totalMethods\": ").append(totalMethods).append(",\n");
        sb.append("  \"verdict\": ").append(jsonString(programVerdictCode(byBucket))).append(",\n");
        sb.append("  \"verdictText\": ").append(jsonString(programVerdict(byBucket, totalMethods))).append(",\n");
        sb.append("  \"counts\": {")
          .append("\"terminates\": ").append(byBucket.get(Bucket.ALWAYS).size())
          .append(", \"closedWorld\": ").append(byBucket.get(Bucket.CLOSED_WORLD).size())
          .append(", \"precondition\": ").append(byBucket.get(Bucket.PRECONDITION).size())
          .append(", \"mightNot\": ").append(byBucket.get(Bucket.MIGHT_NOT).size())
          .append(", \"nonTerminating\": ").append(byBucket.get(Bucket.NEVER).size())
          .append("},\n");
        sb.append("  \"methods\": [");
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            sb.append(i == 0 ? "\n" : ",\n");
            sb.append("    {\"signature\": ").append(jsonString(e.signature))
              .append(", \"bucket\": ").append(jsonString(e.bucket.name()))
              .append(", \"note\": ").append(e.note == null || e.note.isEmpty()
                      ? "null" : jsonString(e.note))
              .append("}");
        }
        sb.append(entries.isEmpty() ? "]\n" : "\n  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /** A stable machine token for the whole-program verdict, parallel to the prose of
     *  {@link #programVerdict}: {@code HAS_NON_TERMINATING_RUN} (some method proven to
     *  diverge), {@code MAY_NOT_TERMINATE} (some method unproven), {@code
     *  TERMINATES_CLOSED_WORLD} (all terminate, some only under a precondition — CLOSED_WORLD
     *  or PRECONDITION bucket; in both cases every call here provably meets it, or its
     *  caller would be unproven and preempt this code), or {@code
     *  TERMINATES_OPEN_WORLD} (all terminate for every input). */
    private static String programVerdictCode(Map<Bucket, List<Entry>> byBucket) {
        if (!byBucket.get(Bucket.NEVER).isEmpty())     return "HAS_NON_TERMINATING_RUN";
        if (!byBucket.get(Bucket.MIGHT_NOT).isEmpty()) return "MAY_NOT_TERMINATE";
        if (!byBucket.get(Bucket.CLOSED_WORLD).isEmpty()
                || !byBucket.get(Bucket.PRECONDITION).isEmpty())
            return "TERMINATES_CLOSED_WORLD";
        return "TERMINATES_OPEN_WORLD";
    }

    /** Minimal JSON string literal: quotes, and escapes the characters JSON requires
     *  (backslash, double-quote, and control characters). */
    private static String jsonString(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n");  break;
                case '\r': b.append("\\r");  break;
                case '\t': b.append("\\t");  break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    /**
     * The one-line whole-program verdict — the headline the POJA deploy gate reads. It is
     * the honest CONJUNCTION over every reported method, and it never overstates: a single
     * proven-diverging method makes the program "has a non-terminating run"; any unproven
     * method makes it "may not terminate"; and if everything terminates but some methods do
     * so only as the program actually calls them, the program TERMINATES only closed-world
     * (never claimed unconditional). Open-world "terminates" is reserved for the case where
     * every method is proven to terminate for ALL inputs.
     */
    private static String programVerdict(Map<Bucket, List<Entry>> byBucket, int total) {
        int never = byBucket.get(Bucket.NEVER).size();
        int mightNot = byBucket.get(Bucket.MIGHT_NOT).size();
        int closed = byBucket.get(Bucket.CLOSED_WORLD).size()
                + byBucket.get(Bucket.PRECONDITION).size();
        if (never > 0) {
            StringBuilder sb = new StringBuilder("Program: HAS A NON-TERMINATING RUN (")
                    .append(never).append(" proven non-terminating");
            if (mightNot > 0) sb.append(", ").append(mightNot).append(" unproven");
            return sb.append(")").toString();
        }
        if (mightNot > 0)
            return "Program: MAY NOT TERMINATE (" + mightNot
                    + (mightNot == 1 ? " method unproven)" : " methods unproven)");
        // "every call here meets" is exact at PROGRAM level even for the PRECONDITION
        // bucket (whose per-method header claims nothing about call sites): this branch is
        // only reached with zero NEVER/MIGHT_NOT methods, so every caller of a conditional
        // method is itself proven — its calls provably meet the precondition.
        if (closed > 0)
            return "Program: TERMINATES (closed-world — " + closed
                    + (closed == 1 ? " method" : " methods")
                    + " only under a precondition every call here meets)";
        return "Program: TERMINATES (all " + total
                + (total == 1 ? " method, " : " methods, ") + "open-world)";
    }
}
