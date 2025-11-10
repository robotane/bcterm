package fr.univreunion.bcterm.rank;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * Locks in the architectural invariant that makes the ranking solver
 * externalisable (#17): the standalone engine packages — the ITS data model
 * ({@code its.*}), the ranking engine ({@code ranking.*}) and the CLI
 * ({@code rank.*}) — must NOT depend on any BCTerm bytecode-pipeline package
 * ({@code analysis.*}, {@code clp.*}, {@code loader.*}, {@code program.*}). Their
 * only couplings are the JDK, Apron and each other, so they can be lifted into a
 * standalone Maven module (or reused by a non-JVM front-end) without dragging in
 * the bytecode analyses.
 *
 * <p>This is the compiler-equivalent guarantee a separate module would give,
 * enforced as a test so a stray {@code import} cannot silently re-couple them.
 * (The single PL→ITS bridge, {@link fr.univreunion.bcterm.clp.ItsConstraints},
 * deliberately lives on the {@code clp} side, not in {@code its}.)
 */
public class DecouplingArchitectureTest {

    private static final String[] ENGINE_PACKAGES = {
        "src/main/java/fr/univreunion/bcterm/its",
        "src/main/java/fr/univreunion/bcterm/ranking",
        "src/main/java/fr/univreunion/bcterm/rank",
    };

    private static final Pattern FORBIDDEN = Pattern.compile(
        "^\\s*import\\s+fr\\.univreunion\\.bcterm\\.(analysis|clp|loader|program)\\.");

    @Test
    public void engineHasNoBytecodePipelineImports() throws IOException {
        List<String> violations = new ArrayList<String>();
        for (String pkgDir : ENGINE_PACKAGES) {
            Path dir = Paths.get(pkgDir);
            if (!Files.isDirectory(dir)) continue;   // package may not exist yet
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                    for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                        if (FORBIDDEN.matcher(line).find()) {
                            violations.add(p + " : " + line.trim());
                        }
                    }
                }
            }
        }
        assertTrue("engine packages must not import the bytecode pipeline "
                + "(analysis/clp/loader/program) — keeps the ranking solver "
                + "externalisable. Violations:\n" + String.join("\n", violations),
                violations.isEmpty());
    }
}
