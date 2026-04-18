package fr.univreunion.bcterm.solver;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Registry of available termination provers, looked up by CLI name. Frozen at
 * class-initialization time: the map is unmodifiable, so it is safe to read
 * from any thread without synchronization (SMELL-04).
 */
public class ProverRegistry {

    private static final Map<String, TerminationProver> PROVERS;

    static {
        Map<String, TerminationProver> provers = new LinkedHashMap<>();
        provers.put("binterm", new BinTermProver());
        provers.put("swipl",   new SwiPlProver());
        PROVERS = Collections.unmodifiableMap(provers);
    }

    /** @return prover for the given name, or null if unknown */
    public static TerminationProver get(String name) {
        return PROVERS.get(name.toLowerCase());
    }

    public static Iterable<String> names() {
        return PROVERS.keySet();
    }
}
