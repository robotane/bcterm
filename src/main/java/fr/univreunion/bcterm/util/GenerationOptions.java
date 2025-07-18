package fr.univreunion.bcterm.util;

import java.util.concurrent.Callable;

/**
 * Per-run generation switches.
 *
 * The historical example runner writes DOT/PNG artifacts while analyses run.
 * CLP-only exports need the same analyses without those side effects.
 */
public final class GenerationOptions {
    private static final ThreadLocal<Boolean> MEMORY_GRAPHS_ENABLED =
            ThreadLocal.withInitial(() -> Boolean.TRUE);

    private GenerationOptions() {
    }

    public static boolean isMemoryGraphGenerationEnabled() {
        return MEMORY_GRAPHS_ENABLED.get().booleanValue();
    }

    public static <T> T withoutMemoryGraphs(Callable<T> action) {
        Boolean previous = MEMORY_GRAPHS_ENABLED.get();
        MEMORY_GRAPHS_ENABLED.set(Boolean.FALSE);
        try {
            return action.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("CLP-only generation failed", e);
        } finally {
            MEMORY_GRAPHS_ENABLED.set(previous);
        }
    }
}
