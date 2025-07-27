package fr.univreunion.bcterm.solver;

import java.util.LinkedHashMap;
import java.util.Map;

/** Registry of available termination provers, looked up by CLI name. */
public class ProverRegistry {

    private static final Map<String, TerminationProver> PROVERS = new LinkedHashMap<>();

    static {
        register("binterm", new BinTermProver());
        register("swipl",   new SwiPlProver());
    }

    public static void register(String name, TerminationProver prover) {
        PROVERS.put(name.toLowerCase(), prover);
    }

    /** @return prover for the given name, or null if unknown */
    public static TerminationProver get(String name) {
        return PROVERS.get(name.toLowerCase());
    }

    public static Iterable<String> names() {
        return PROVERS.keySet();
    }
}
