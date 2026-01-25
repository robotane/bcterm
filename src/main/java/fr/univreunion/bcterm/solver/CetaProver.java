package fr.univreunion.bcterm.solver;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Formal certifier of RaTI's termination verdicts via <b>CeTA</b> (IsaFoR,
 * University of Innsbruck — a proof checker whose kernel is verified in
 * Isabelle/HOL). Given a KoAT-format path-length ITS that RaTI proves terminating,
 * it has RaTI emit a CPF LTS termination certificate ({@code rati.jar --cpf}) and
 * runs CeTA on it; a {@code CERTIFIED} answer is a machine-checked proof that the
 * <em>ITS</em> terminates.
 *
 * <p><b>Scope.</b> CeTA certifies the ranking step — that the emitted ITS terminates —
 * not the bytecode→ITS path-length abstraction that produced it (that link stays
 * trusted). A {@code REJECTED} is therefore significant: a sound checker refusing a
 * certificate RaTI produced points at an exporter or ranking-soundness bug to
 * investigate. {@code NOT_EXPORTABLE} means RaTI proved it by a technique the CPF
 * exporter does not yet encode (loop summary / multiphase / disjunctive) — terminating
 * but not certified, never wrong.
 *
 * <p>Runs the CeTA binary fetched by {@code solvers/ceta/fetch.sh} (overridable via
 * {@code -Dbcterm.ceta}) and reuses {@link RatiProver}'s jar/native-lib resolution.
 */
public final class CetaProver {

    private static final int TIMEOUT_SECONDS = 120;

    /** Outcome of certifying one KoAT ITS. */
    public enum CetaResult {
        /** CeTA machine-checked the certificate: the ITS provably terminates. */
        CERTIFIED,
        /** CeTA refused the certificate — an exporter / ranking-soundness bug to review. */
        REJECTED,
        /** RaTI proves it terminating but by a technique the CPF exporter does not encode. */
        NOT_EXPORTABLE,
        /** The CeTA binary or the RaTI jar is missing. */
        NOT_AVAILABLE,
        /** Infrastructure failure (I/O, timeout, unexpected output). */
        ERROR
    }

    public String name() { return "CeTA"; }

    /** The CeTA executable ({@code solvers/ceta/ceta}, overridable via {@code -Dbcterm.ceta}). */
    static File cetaBin() {
        String override = System.getProperty("bcterm.ceta");
        return override != null ? new File(override).getAbsoluteFile()
                                : RatiProver.locate("solvers/ceta/ceta");
    }

    /** True iff both the CeTA binary and the RaTI jar are present. */
    public static boolean isAvailable() {
        return cetaBin().canExecute() && RatiProver.isAvailable();
    }

    /**
     * Certifies termination of the KoAT-format ITS in {@code koatFile}: exports a CPF
     * certificate with RaTI, then checks it with CeTA.
     */
    public CetaResult certify(File koatFile) {
        if (!isAvailable()) return CetaResult.NOT_AVAILABLE;
        File cpf;
        try {
            cpf = File.createTempFile("bcterm-ceta-", ".cpf.xml");
        } catch (IOException e) {
            return CetaResult.ERROR;
        }
        try {
            CetaResult exported = exportCpf(koatFile, cpf);
            if (exported != null) return exported;          // NOT_EXPORTABLE / ERROR
            return runCeta(cpf);
        } finally {
            cpf.delete();
        }
    }

    /** Runs {@code rati.jar --cpf}; returns a terminal result on failure, or null on success (file written). */
    private CetaResult exportCpf(File koatFile, File cpf) {
        File jar = RatiProver.jar(), lib = RatiProver.libDir();
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        List<String> cmd = new ArrayList<String>();
        cmd.add(java);
        cmd.add("-Djava.library.path=" + lib.getAbsolutePath());
        cmd.add("--enable-native-access=ALL-UNNAMED");
        cmd.add("-jar");
        cmd.add(jar.getAbsolutePath());
        cmd.add(koatFile.getAbsolutePath());
        cmd.add("--quiet");
        cmd.add("--cpf");
        cmd.add(cpf.getAbsolutePath());
        Integer exit = run(cmd, lib);
        if (exit == null) return CetaResult.ERROR;
        // rati writes the CPF only on a TERMINATES verdict it can export; an empty file
        // means terminating-but-unexportable (or not terminating, which the caller does
        // not invoke us for).
        if (cpf.length() == 0) return CetaResult.NOT_EXPORTABLE;
        return null;
    }

    /** Runs the CeTA binary on the certificate and maps its answer. */
    private CetaResult runCeta(File cpf) {
        List<String> cmd = new ArrayList<String>();
        cmd.add(cetaBin().getAbsolutePath());
        cmd.add(cpf.getAbsolutePath());
        StringBuilder out = new StringBuilder();
        Integer exit = run(cmd, null, out);
        if (exit == null) return CetaResult.ERROR;
        for (String line : out.toString().split("\\R")) {
            String t = line.trim();
            if (t.equals("CERTIFIED")) return CetaResult.CERTIFIED;
            if (t.equals("REJECTED")) return CetaResult.REJECTED;
        }
        System.err.println("[CeTA] no CERTIFIED/REJECTED verdict in output");
        return CetaResult.ERROR;
    }

    private Integer run(List<String> cmd, File ldLibDir) {
        return run(cmd, ldLibDir, null);
    }

    /** Runs a subprocess with a timeout, draining stdout (into {@code sink} if given). */
    private Integer run(List<String> cmd, File ldLibDir, StringBuilder sink) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            if (ldLibDir != null)
                pb.environment().merge("LD_LIBRARY_PATH", ldLibDir.getAbsolutePath(),
                        (old, add) -> add + File.pathSeparator + old);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            final InputStream is = p.getInputStream();
            final java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            Thread drainer = new Thread(() -> {
                try { is.transferTo(sink == null ? OutputStream.nullOutputStream() : buf); }
                catch (IOException ignored) { /* closed on destroy */ }
            }, "ceta-stdout");
            drainer.setDaemon(true);
            drainer.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                System.err.println("[CeTA] timeout after " + TIMEOUT_SECONDS + "s");
                return null;
            }
            drainer.join(1000);
            if (sink != null) synchronized (buf) { sink.append(buf.toString(StandardCharsets.UTF_8)); }
            return p.exitValue();
        } catch (IOException | InterruptedException e) {
            System.err.println("[CeTA] error: " + e.getMessage());
            return null;
        }
    }
}
