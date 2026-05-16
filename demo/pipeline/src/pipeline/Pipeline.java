package pipeline;

/**
 * Entry point wiring the whole mini job-processing engine together. Its call sites are what
 * pin the closed-world precondition of {@code backoff} (the positive steps), so this class is
 * where "terminates as called in this program" gets its meaning; the acyclic task chain it
 * builds keeps {@code totalCost}'s proof-demanded precondition honest, but unverified.
 *
 * <p>Build and analyse (from the repo root):
 * <pre>{@code
 *   bash demo/pipeline/build.sh
 *   LD_LIBRARY_PATH=solvers/rati/lib java -Dbcterm.report=true \
 *       -jar target/bcterm.jar demo/pipeline/pipeline.jar --ranking --complexity
 * }</pre>
 */
public final class Pipeline {

    private Pipeline() {}

    public static void main(String[] args) {
        // --- ALWAYS: pure arithmetic, terminates for every input -------------------------
        long sum = MathUtil.checksum(1000);
        int bounded = MathUtil.clamp((int) (sum % 20), 0, 10);

        // --- CLOSED_WORLD (numeric): every call site passes a positive step, so backoff is
        //     proved only under the call-site hull step >= 1 --------------------------------
        RetryPolicy policy = new RetryPolicy(64);
        int r1 = policy.backoff(100, 1);
        int r2 = policy.backoff(64, 8);

        // --- PRECONDITION: an acyclic chain of sub-tasks; totalCost is proved only under
        //     the proof-demanded "this acyclic", never checked at this call site ----------
        Task chain = new Task("compile", 3, new Task("test", 5, new Task("package", 7, null)));
        int total = chain.totalCost();

        // A cyclic chain also lives in the heap (its existence is why totalCost cannot be
        // proved open-world). It is intentionally never walked.
        Task loop = new Task("loop", 1, null);
        loop.next = loop;

        // --- MIGHT_NOT: hailstone settling, honestly unproven ----------------------------
        int settle = Scheduler.schedule(27);

        // --- NEVER: the latent bug — a worker whose counter is never drained -------------
        Worker worker = new Worker("indexer");
        worker.run();

        System.out.println(sum + " " + bounded + " " + r1 + " " + r2 + " " + total + " " + settle);
    }
}
