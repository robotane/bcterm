package fr.univreunion.bcterm;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * External-call policy for the deploy gate (poja_deploy_gate TODO #4). On
 * serverless, a function is billed for its whole wall-clock duration, so a
 * blocking call to an external service (an S3 transfer's {@code Future.get()}, a
 * {@code CompletableFuture.join()}, blocking I/O) is a cost concern distinct from
 * a non-terminating loop. The termination backend cannot see inside an unloaded
 * library callee, so a method that merely <em>calls</em> one is reported UNKNOWN —
 * lumping "blocks on external I/O" together with "has a non-rankable loop".
 *
 * <p>This advisor separates the two, soundly and without changing any verdict: it
 * scans a method's body for callees the {@link Program} cannot resolve (external /
 * unloaded), flags the recognised blocking ones, and detects whether the method
 * has an internal loop of its own. An UNKNOWN method with <em>no</em> internal
 * loop is unprovable only because of its external callees — it terminates
 * structurally and the advisory points at the calls to review for billing; an
 * UNKNOWN method <em>with</em> a loop is a genuine termination concern (e.g.
 * {@code ListGrouper.apply}).
 */
public final class ExternalCallAdvisor {

    private ExternalCallAdvisor() {}

    /** What the scan found for one method. */
    public static final class Advisory {
        /** External (unresolved) callees, rendered {@code SimpleOwner.method}. */
        public final Set<String> externalCalls;
        /** The subset recognised as blocking / I/O (the billing-relevant ones). */
        public final Set<String> blockingCalls;
        /** Whether the method has a loop of its own (a CFG back-edge). */
        public final boolean hasInternalLoop;
        /** Whether the method calls any LOADED method (which may itself diverge). */
        public final boolean hasLoadedCallee;

        Advisory(Set<String> externalCalls, Set<String> blockingCalls,
                boolean hasInternalLoop, boolean hasLoadedCallee) {
            this.externalCalls = externalCalls;
            this.blockingCalls = blockingCalls;
            this.hasInternalLoop = hasInternalLoop;
            this.hasLoadedCallee = hasLoadedCallee;
        }

        public boolean hasExternalCall() { return !externalCalls.isEmpty(); }
        public boolean hasBlockingCall() { return !blockingCalls.isEmpty(); }

        /**
         * Short reason for an UNKNOWN verdict, or {@code null} (bare verdict stands).
         * <ul>
         *   <li>An internal loop → a genuine non-rankable loop/recursion.</li>
         *   <li>Loop-free with external callees and <em>no</em> loaded callee → the
         *       method genuinely terminates structurally (an external call creates no
         *       divergent edge), so it is only unprovable for billing reasons.</li>
         * </ul>
         * When the method is loop-free but DOES call a loaded method, that callee may
         * be the divergence source (e.g. a controller delegating to a non-terminating
         * service), so no claim is made — attributing the UNKNOWN to a benign external
         * call like {@code List.of} would be misleading. Bare UNKNOWN, honestly.
         */
        public String unknownReason() {
            if (hasInternalLoop) return "non-rankable loop/recursion";
            if (hasExternalCall() && !hasLoadedCallee) {
                Set<String> shown = hasBlockingCall() ? blockingCalls : externalCalls;
                return "external call" + (hasBlockingCall() ? "/blocking" : "")
                        + ": " + String.join(", ", shown)
                        + " — terminates structurally; review for billing";
            }
            return null;
        }
    }

    /** Scans {@code m} against the loaded {@code program}. */
    public static Advisory scan(Method m, Program program) {
        Set<String> external = new LinkedHashSet<String>();
        Set<String> blocking = new LinkedHashSet<String>();
        boolean loadedCallee = false;
        CFG cfg = m.getCfg();
        if (cfg != null) {
            for (BasicBlock b : cfg.getBlocks()) {
                for (BytecodeInstruction instr : b.getInstructions()) {
                    if (!(instr instanceof CallInstruction)) continue;
                    CallInstruction call = (CallInstruction) instr;
                    if (isExternal(call, program)) {
                        String label = simpleOwner(call) + "." + call.getMethodName();
                        external.add(label);
                        if (isBlocking(call)) blocking.add(label);
                    } else {
                        loadedCallee = true;
                    }
                }
            }
        }
        return new Advisory(external, blocking, hasBackEdge(cfg), loadedCallee);
    }

    /** A callee the program does not load — its body is invisible to the analysis. */
    private static boolean isExternal(CallInstruction call, Program program) {
        return program.resolve(call.getImplementationClasses(),
                call.getMethodName(), call.getSignature()) == null;
    }

    /** Recognised blocking / I/O primitives whose wall-clock cost a billing gate should surface. */
    private static boolean isBlocking(CallInstruction call) {
        String m = call.getMethodName();
        for (String owner : call.getImplementationClasses()) {
            String o = owner.replace('/', '.');
            boolean future = o.contains("Future") || o.startsWith("java.util.concurrent.");
            if (future && (m.equals("get") || m.equals("join") || m.equals("await")
                    || m.equals("awaitTermination") || m.equals("take") || m.equals("acquire"))) {
                return true;
            }
            // AWS SDK and blocking JDK I/O: any call is a remote/disk round-trip.
            if (o.startsWith("software.amazon.") || o.startsWith("com.amazonaws.")
                    || o.startsWith("java.io.") || o.startsWith("java.net.")
                    || o.startsWith("java.nio.")) {
                return true;
            }
        }
        return false;
    }

    /** Last path segment of the (first) receiver type, e.g. {@code CompletableFuture}. */
    private static String simpleOwner(CallInstruction call) {
        List<String> impls = call.getImplementationClasses();
        if (impls.isEmpty()) return "?";
        String o = impls.get(0);
        int slash = o.lastIndexOf('/');
        return slash >= 0 ? o.substring(slash + 1) : o;
    }

    /** Whether the CFG has a back-edge (a loop), by DFS over the reachable graph. */
    private static boolean hasBackEdge(CFG cfg) {
        if (cfg == null || cfg.getBlocks().isEmpty()) return false;
        Set<BasicBlock> visited = new HashSet<BasicBlock>();
        for (BasicBlock root : cfg.getBlocks()) {
            if (visited.contains(root)) continue;
            Set<BasicBlock> onStack = new HashSet<BasicBlock>();
            Deque<BasicBlock> stack = new ArrayDeque<BasicBlock>();
            Deque<java.util.Iterator<BasicBlock>> iters = new ArrayDeque<java.util.Iterator<BasicBlock>>();
            stack.push(root); onStack.add(root); visited.add(root);
            iters.push(cfg.successorsOf(root).iterator());
            while (!stack.isEmpty()) {
                java.util.Iterator<BasicBlock> it = iters.peek();
                if (it.hasNext()) {
                    BasicBlock s = it.next();
                    if (onStack.contains(s)) return true;        // back-edge
                    if (visited.add(s)) {
                        stack.push(s); onStack.add(s);
                        iters.push(cfg.successorsOf(s).iterator());
                    }
                } else {
                    iters.pop();
                    onStack.remove(stack.pop());
                }
            }
        }
        return false;
    }
}
