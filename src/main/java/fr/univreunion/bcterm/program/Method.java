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

    public BasicBlock getStartBlock() {
        List<BasicBlock> blocks = cfg.getBlocks();
        return blocks.isEmpty() ? null : blocks.get(0);
    }

    @Override
    public String toString() {
        return name + signature;
    }
}
