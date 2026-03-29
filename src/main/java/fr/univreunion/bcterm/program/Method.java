package fr.univreunion.bcterm.program;

import java.util.List;

/**
 * A single method: name, signature, and control-flow graph.
 *
 * <p>This is the structural carrier — analyses traverse the CFG and build
 * abstract denotations from it (see
 * {@link fr.univreunion.bcterm.denotational.AbstractDenotation}). The legacy
 * operational {@code execute(JVMState, AnalysisEngine)} that lived here has
 * been moved to attic; the paper-faithful pipeline composes denotations
 * directly, with no concrete state on the side.
 *
 * <p>{@link #inputTypes} corresponds to {@code input(κ.m)} of Secci &amp;
 * Spoto SAS 2005 Def 3 (p.5): the type environment at method entry, with
 * {@code this} at slot 0 and the formal parameters at slots 1…p.
 * {@link #outputType} is the return type ({@code "void"} when absent).
 */
public final class Method {

    private final String name;
    private final String signature;
    private final CFG cfg;
    private final TypeEnvironment inputTypes;
    private final String outputType;
    private Program program;
    /**
     * Simple name of the class that declares this method (e.g. {@code "LinkedList"}).
     * Empty until the importer sets it. Together with {@link #name} and
     * {@link #signature} it forms the method's whole-program identity, so two
     * classes can declare a method of the same bare name without colliding.
     */
    private String declaringClass = "";
    /** JVM access flags ({@link java.lang.reflect.Modifier}); -1 when unknown. */
    private int accessFlags = -1;
    /**
     * Source-level names of the formal parameters, indexed by JVM local slot
     * ({@code this} at slot 0 for an instance method). Populated only when the class
     * carries debug info (a {@code -g} {@code LocalVariableTable} or a {@code -parameters}
     * {@code MethodParameters} attribute) AND the report is requested
     * ({@code -Dbcterm.report}); {@code null} otherwise, so the default path is unaffected.
     * Presentation only — never used as an identity or analysis input.
     */
    private String[] paramNamesBySlot;
    /**
     * Set when the method body contains a bytecode opcode BCTerm cannot model
     * (e.g. arrays, {@code checkcast}). Such a method is NOT analysed: dropping
     * the opcode would corrupt the stack/frame model and yield an unsound verdict
     * or crash. It is reported {@code UNKNOWN} and skipped by the CLP/ITS exporters.
     */
    private boolean unsupported;
    private String unsupportedReason;

    public Method(String name, String signature, CFG cfg,
                  TypeEnvironment inputTypes, String outputType) {
        this.name = name;
        this.signature = signature;
        this.cfg = cfg;
        this.inputTypes = inputTypes;
        this.outputType = outputType;
    }

    public String getName() {
        return name;
    }

    public String getSignature() {
        return signature;
    }

    public String getDeclaringClass() {
        return declaringClass;
    }

    public void setDeclaringClass(String declaringClass) {
        this.declaringClass = declaringClass == null ? "" : declaringClass;
    }

    /**
     * Fully-qualified, immutable identity {@code Class.name(signature)} — the key
     * under which the {@link Program} stores this method. Distinguishes overloads
     * and same-named methods in different classes. This is the method's <em>identity</em>;
     * how it is <em>rendered</em> is a separate concern ({@link #presentationName()}).
     */
    public String qualifiedName() {
        return (declaringClass.isEmpty() ? "" : declaringClass + ".") + name + signature;
    }

    /**
     * Human-facing label for verdict reports: {@code SimpleClass.name(signature)},
     * using the simple (last-segment) declaring-class name. Unlike
     * {@link #presentationName()} — which stays bare when the name is unique, to
     * match the paper's single-class predicate naming — this <em>always</em> carries
     * the class, so a report line is attributable (which {@code accept(Object)};
     * whose synthetic {@code <init>(String,int)} enum constructor). Presentation
     * only: it is not an identity and is not used as a key.
     */
    public String displayName() {
        String simple = declaringClass;
        int slash = simple.lastIndexOf('/');
        if (slash >= 0) simple = simple.substring(slash + 1);
        return (simple.isEmpty() ? "" : simple + ".") + name + signature;
    }

    /**
     * How this method is presented in CLP/ITS predicate names and reports: the bare
     * {@link #name} when that name is unique in the program (paper-faithful, the
     * common single-class case), falling back to the qualified identity only when a
     * same-named method elsewhere would collide. Pure function of the program's
     * method set — no mutable per-method state.
     */
    public String presentationName() {
        return program != null ? program.presentationName(this)
                               : (declaringClass.isEmpty() ? name : qualifiedName());
    }

    /**
     * Collision-free token used to build this method's CLP/ITS predicate names
     * ({@code m_<token>}, {@code b_<token>_<block>}), derived from
     * {@link #presentationName()}.
     */
    public String functorBase() {
        return Program.sanitize(presentationName());
    }

    public CFG getCfg() {
        return cfg;
    }

    public TypeEnvironment getInputTypes() {
        return inputTypes;
    }

    public String getOutputType() {
        return outputType;
    }

    public Program getProgram() {
        return program;
    }

    public void setProgram(Program program) {
        this.program = program;
    }

    public int getAccessFlags() {
        return accessFlags;
    }

    public void setAccessFlags(int accessFlags) {
        this.accessFlags = accessFlags;
    }

    /**
     * Records the source-level parameter names by JVM local slot (see
     * {@link #paramNamesBySlot}). Defensive copy; {@code null} or empty clears them.
     */
    public void setParamNamesBySlot(String[] names) {
        this.paramNamesBySlot = (names == null || names.length == 0) ? null : names.clone();
    }

    /**
     * The source-level name of the formal at JVM local slot {@code slot}, or {@code null}
     * when no debug name is available for it (so callers fall back to the positional
     * {@code this}/{@code arg<i>} label). Always {@code null} on the default path.
     */
    public String paramName(int slot) {
        if (paramNamesBySlot == null || slot < 0 || slot >= paramNamesBySlot.length) return null;
        return paramNamesBySlot[slot];
    }

    /** Whether the body uses an opcode BCTerm cannot model (see {@link #unsupported}). */
    public boolean isUnsupported() {
        return unsupported;
    }

    /** Human-readable list of the unmodelled opcodes, or {@code null}. */
    public String getUnsupportedReason() {
        return unsupportedReason;
    }

    public void markUnsupported(String reason) {
        this.unsupported = true;
        this.unsupportedReason = reason;
    }

    public boolean isStatic() {
        return accessFlags >= 0 && java.lang.reflect.Modifier.isStatic(accessFlags);
    }

    /**
     * Java-source visibility keyword for this method's access flags
     * ({@code "public"}, {@code "protected"}, {@code "private"}, or
     * {@code "package"} for default access). Empty when flags are unknown.
     */
    public String visibility() {
        if (accessFlags < 0) return "";
        if (java.lang.reflect.Modifier.isPublic(accessFlags)) return "public";
        if (java.lang.reflect.Modifier.isProtected(accessFlags)) return "protected";
        if (java.lang.reflect.Modifier.isPrivate(accessFlags)) return "private";
        return "package";
    }

    public BasicBlock getStartBlock() {
        List<BasicBlock> blocks = cfg.getBlocks();
        return blocks.isEmpty() ? null : blocks.get(0);
    }

    @Override
    public String toString() {
        return name + signature;
    }
}
