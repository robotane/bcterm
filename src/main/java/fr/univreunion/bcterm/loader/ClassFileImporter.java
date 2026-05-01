package fr.univreunion.bcterm.loader;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.ParameterNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLengthInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLoadInstruction;
import fr.univreunion.bcterm.bytecode.ArrayStoreInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.NewArrayInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.CatchInstruction;
import fr.univreunion.bcterm.analysis.nullness.BytecodeNonNullAnalysis;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.ShrInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.ConditionalOperand;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Reads a compiled Java .class file and builds a BCTerm {@link Program}.
 *
 * <p>This is the only piece of plumbing that mediates between the JVM
 * specification and BCTerm's paper-aligned bytecode model. The bytecode
 * classes in {@link fr.univreunion.bcterm.bytecode} are pure data; the
 * importer carries the burden of decoding ASM opcodes into them.
 *
 * <h3>Supported JVM opcodes</h3>
 * The modelled subset has grown well beyond the original core and now covers,
 * besides loads/stores, constants and arithmetic: long/float/double constants
 * and arithmetic, numeric conversions, {@code iinc}, shifts and the opaque
 * integer ops ({@code rem}/{@code and}/{@code or}/{@code xor}/{@code ushr}/
 * {@code cmp}); arrays ({@code newarray}/{@code arraylength}/{@code a*load}/
 * {@code a*store}); {@code getstatic}/{@code putstatic}; the operand-stack
 * shuffles ({@code dup*}/{@code swap}/{@code pop*}); {@code tableswitch}/
 * {@code lookupswitch}; {@code monitorenter}/{@code monitorexit};
 * {@code checkcast}/{@code instanceof} (net-zero identities); {@code invoke*}
 * including {@code invokedynamic} (lambdas / string concat); and exceptional
 * {@code try}/{@code catch} edges. An opcode outside the subset does not corrupt
 * the model: it is collected and the method is marked {@code unsupported}
 * (reported UNKNOWN, body skipped) — see {@link #buildCFG}. The authoritative,
 * always-current list is the {@code translate} switch.
 *
 * <h3>Conditional branches</h3>
 * BCTerm encodes a conditional test as the first instruction of each
 * successor block rather than as an explicit branch. {@code IFNULL target}
 * becomes:
 * <ul>
 *   <li>target block prefixed by {@code ifeq null} (the test that succeeded);</li>
 *   <li>fall-through block prefixed by {@code ifne null} (the negation).</li>
 * </ul>
 * The integer ({@code if_icmp*}) and reference-identity ({@code if_acmpeq/ne})
 * two-operand compares are wired the same way (pop-2 prefix on each successor).
 * After this subset only {@code jsr}/{@code ret} reaches the GOTO fall-back.
 *
 * <p>The {@link TypeEnvironment} attached to each method is left empty: the
 * analyses that need type information ({@code BytecodeTypeAnalysis} and the
 * sharing/aliasing passes) recompute it themselves from the bytecode rather
 * than reading it here.
 */
public final class ClassFileImporter {

    private static final Logger logger = Logger.getLogger(ClassFileImporter.class.getName());

    private ClassFileImporter() {}

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    public static Program fromFile(File classFile) throws IOException {
        String fileName = classFile.getName();
        if (fileName.endsWith(".jar")) {
            return fromJar(classFile);          // whole-program load
        }
        if (!fileName.endsWith(".class")) {
            try (InputStream is = new FileInputStream(classFile)) {
                return fromStream(fileName, is);
            }
        }
        String programName = fileName.substring(0, fileName.length() - 6);
        ClassNode main = readClassNode(classFile);
        Program program = new Program(programName);

        // Application extraction (JULIA, Spoto-Mesnard-Payet; reachability à la
        // Palsberg-Schwartzbach 1991). Analysing one class soundly needs every
        // APPLICATION class it can reach — a separate-file list {@code Node}, a helper,
        // a supertype, a nested {@code Outer$Inner} — not just the named file. A call
        // into a NOT-loaded application class is otherwise treated as an open-world
        // library callee, which conservatively havocs its reference actuals' path
        // length (the receiver of {@code p.next()}/{@code p.receive(..)}) and turns a
        // provable list traversal UNKNOWN — a chargement artefact absent from the
        // whole-jar load. We load the transitive closure of referenced types that
        // exist under the classpath ROOT inferred from the named file; a referenced
        // type ABSENT from the root ({@code java.*}, external libraries) is the
        // application/library boundary and stays open-world by design.
        File root = classpathRoot(classFile, main.name);
        Map<String, ClassNode> loaded = new LinkedHashMap<String, ClassNode>();
        loaded.put(main.name, main);
        Deque<String> work = new ArrayDeque<String>();
        referencedClasses(main, work);
        while (!work.isEmpty()) {
            String internal = work.poll();
            if (loaded.containsKey(internal) || isLibraryClass(internal) || root == null) continue;
            File cf = new File(root, internal + ".class");
            if (!cf.isFile()) continue;          // library boundary: not an application class
            try {
                ClassNode cn = readClassNode(cf);
                loaded.put(internal, cn);
                referencedClasses(cn, work);
            } catch (Exception e) {
                logger.warning("Skipping reachable class " + internal + " — " + e.getMessage());
            }
        }
        for (ClassNode cn : loaded.values()) {   // main first (insertion order)
            try {
                addClass(program, cn);
            } catch (Exception e) {
                logger.warning("Skipping class " + cn.name + " — " + e.getMessage());
            }
        }
        StaticInvariantHoisting.apply(program);
        injectClinitTriggers(program);
        return program;
    }

    /**
     * ASM parsing flags. Frames are always recomputed locally (we never trust stored
     * frames). Debug info ({@code LocalVariableTable}, line numbers) is normally skipped
     * for speed/footprint; it is kept ONLY when the human-readable report is requested
     * ({@code -Dbcterm.report}), so the report can render source parameter names. The
     * default path is unchanged — same flags, same verdicts. {@code buildCFG} already
     * skips the debug pseudo-nodes (line 493: {@code LineNumberNode}/{@code FrameNode}),
     * so keeping them changes nothing but the parameter-name availability.
     */
    private static int parseFlags() {
        return Boolean.getBoolean("bcterm.report")
                ? ClassReader.SKIP_FRAMES
                : ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES;
    }

    /** Parses a {@code .class} file into an ASM {@link ClassNode} (see {@link #parseFlags}). */
    private static ClassNode readClassNode(File classFile) throws IOException {
        try (InputStream is = new FileInputStream(classFile)) {
            ClassNode cn = new ClassNode();
            new ClassReader(is).accept(cn, parseFlags());
            return cn;
        }
    }

    /**
     * The classpath root for application extraction: the directory under which a
     * class's {@code .class} file sits at {@code <internalName>.class}. Inferred by
     * stripping that suffix from the named file's path; falls back to the file's own
     * directory when the layout does not match (default package, renamed file).
     */
    private static File classpathRoot(File classFile, String internalName) {
        String abs = classFile.getAbsolutePath();
        String suffix = internalName.replace('/', File.separatorChar) + ".class";
        if (abs.endsWith(suffix)) {
            String r = abs.substring(0, abs.length() - suffix.length());
            return new File(r.isEmpty() ? "." : r);
        }
        return classFile.getAbsoluteFile().getParentFile();
    }

    /** JDK / runtime classes never live under the application root — skip the probe. */
    private static boolean isLibraryClass(String internal) {
        return internal.startsWith("java/") || internal.startsWith("javax/")
                || internal.startsWith("jdk/") || internal.startsWith("sun/")
                || internal.startsWith("com/sun/");
    }

    /** Adds every class internal name {@code cn} references (supertypes, descriptors, instruction operands) to {@code work}. */
    private static void referencedClasses(ClassNode cn, Deque<String> work) {
        if (cn.superName != null) work.add(cn.superName);
        if (cn.interfaces != null) work.addAll(cn.interfaces);
        if (cn.fields != null) {
            for (FieldNode f : cn.fields) addDescriptorClasses(f.desc, work);
        }
        if (cn.methods == null) return;
        for (MethodNode m : cn.methods) {
            addDescriptorClasses(m.desc, work);
            if (m.instructions == null) continue;
            for (AbstractInsnNode in = m.instructions.getFirst(); in != null; in = in.getNext()) {
                if (in instanceof MethodInsnNode) {
                    MethodInsnNode mi = (MethodInsnNode) in;
                    addInternalName(mi.owner, work);
                    addDescriptorClasses(mi.desc, work);
                } else if (in instanceof FieldInsnNode) {
                    FieldInsnNode fi = (FieldInsnNode) in;
                    addInternalName(fi.owner, work);
                    addDescriptorClasses(fi.desc, work);
                } else if (in instanceof TypeInsnNode) {
                    addInternalName(((TypeInsnNode) in).desc, work);
                } else if (in instanceof MultiANewArrayInsnNode) {
                    addDescriptorClasses(((MultiANewArrayInsnNode) in).desc, work);
                } else if (in instanceof LdcInsnNode) {
                    Object c = ((LdcInsnNode) in).cst;
                    if (c instanceof Type) addDescriptorClasses(((Type) c).getDescriptor(), work);
                } else if (in instanceof InvokeDynamicInsnNode) {
                    InvokeDynamicInsnNode id = (InvokeDynamicInsnNode) in;
                    addDescriptorClasses(id.desc, work);
                    if (id.bsmArgs != null) {
                        for (Object a : id.bsmArgs) {
                            if (a instanceof Type) addDescriptorClasses(((Type) a).getDescriptor(), work);
                            else if (a instanceof Handle) addInternalName(((Handle) a).getOwner(), work);
                        }
                    }
                }
            }
        }
    }

    /** Adds an instruction-operand owner (an internal name, or an array descriptor for array ops). */
    private static void addInternalName(String owner, Deque<String> work) {
        if (owner == null || owner.isEmpty()) return;
        if (owner.charAt(0) == '[') { addDescriptorClasses(owner, work); return; }
        work.add(owner);
    }

    /** Adds the object-type internal names mentioned in a field/method/type descriptor. */
    private static void addDescriptorClasses(String desc, Deque<String> work) {
        if (desc == null || desc.isEmpty()) return;
        if (desc.charAt(0) == '(') {            // method descriptor
            for (Type t : Type.getArgumentTypes(desc)) addObjectType(t, work);
            addObjectType(Type.getReturnType(desc), work);
        } else {
            addObjectType(Type.getType(desc), work);
        }
    }

    private static void addObjectType(Type t, Deque<String> work) {
        if (t.getSort() == Type.ARRAY) t = t.getElementType();
        if (t.getSort() == Type.OBJECT) work.add(t.getInternalName());
    }

    public static Program fromBytes(String programName, byte[] classBytes) throws IOException {
        return fromStream(programName, new ByteArrayInputStream(classBytes));
    }

    public static Program fromStream(String programName, InputStream is) throws IOException {
        ClassNode cn = new ClassNode();
        new ClassReader(is).accept(cn, parseFlags());

        String simpleName = simpleClassName(cn.name);
        String name = (programName == null || programName.isEmpty()) ? simpleName : programName;
        Program program = new Program(name);
        addClass(program, cn);
        StaticInvariantHoisting.apply(program);
        injectClinitTriggers(program);
        return program;
    }

    /**
     * Whole-program load: imports every {@code .class} entry of a jar into a
     * single {@link Program}, so interprocedural analysis sees every callee
     * (the open-world gap behind e.g. the Init benchmark). Methods carry their
     * declaring class, so same-named methods in different classes do not collide.
     *
     * <p><b>Caveat (audit S3):</b> the declaring class is the <em>simple</em> name
     * ({@link #simpleClassName}), so two top-level classes with the same simple name
     * in different packages ({@code a.Foo} and {@code b.Foo}) share an identity key.
     * Rather than let the second silently overwrite the first (which could resolve a
     * call to the wrong body — unsound), {@link fr.univreunion.bcterm.program.Program#addMethod}
     * detects the key clash and marks BOTH colliding methods unsupported, so the
     * verdict degrades to UNKNOWN. Full fidelity (package through CHA / resolution /
     * {@code <clinit>} / functor naming) is the fully-qualified-identity deep chantier.
     */
    public static Program fromJar(File jarFile) throws IOException {
        String fileName = jarFile.getName();
        String programName = fileName.endsWith(".jar")
                ? fileName.substring(0, fileName.length() - 4) : fileName;
        Program program = new Program(programName);
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarFile)) {
            java.util.Enumeration<java.util.jar.JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                java.util.jar.JarEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".class")) continue;
                try (InputStream is = jar.getInputStream(entry)) {
                    ClassNode cn = new ClassNode();
                    new ClassReader(is).accept(cn, parseFlags());
                    addClass(program, cn);
                } catch (Exception e) {
                    logger.warning("Skipping class " + entry.getName() + " — " + e.getMessage());
                }
            }
        }
        StaticInvariantHoisting.apply(program);
        injectClinitTriggers(program);
        return program;
    }

    private static void addClass(Program program, ClassNode cn) {
        // Fully-qualified identity (audit B.1): the raw INTERNAL name (e.g.
        // {@code a/Foo}), not the simple name, so two classes with the same simple
        // name in different packages stay distinct through method identity, CHA,
        // resolution and <clinit> triggering. The internal '/' form is kept (not
        // dotted) so it carries no '.', which CallInstruction relies on to split
        // owner from method name. Signatures stay simple (typeToSimple) — readable
        // and dot-free. Display simplification is a presentation concern
        // (Program.presentationName), separate from identity.
        String declaringClass = cn.name;
        // Record the class's direct supertypes (superclass + interfaces) so virtual
        // calls can be resolved by Class Hierarchy Analysis (Program.concreteImplementations).
        List<String> supertypes = new ArrayList<>();
        if (cn.superName != null) supertypes.add(cn.superName);
        if (cn.interfaces != null) {
            for (String itf : cn.interfaces) supertypes.add(itf);
        }
        program.addSupertypes(declaringClass, supertypes);
        for (MethodNode mn : cn.methods) {
            importMethod(mn, program, declaringClass, cn.name);
        }
    }

    // -------------------------------------------------------------------------
    // Method import
    // -------------------------------------------------------------------------

    private static void importMethod(MethodNode mn, Program program, String declaringClass,
            String ownerInternal) {
        if ((mn.access & Opcodes.ACC_ABSTRACT) != 0) return;
        if ((mn.access & Opcodes.ACC_NATIVE) != 0) return;
        if (mn.instructions.size() == 0) return;
        try {
            // Fail-safe: any opcode BCTerm cannot model is collected here. We do NOT
            // silently drop it — dropping corrupts the stack/frame model (an unsound
            // verdict or a "no such variable" crash downstream). The method is still
            // imported (so it is reported and its calls are seen) but marked
            // unsupported, which makes its verdict UNKNOWN and skips its CLP/ITS body.
            java.util.LinkedHashSet<String> unsupportedOps = new java.util.LinkedHashSet<>();
            // Lambda points-to (audit 1b): resolve each functional-interface call whose
            // receiver is a local closure to its lambda$X$N body, and register every
            // closure-creating invokedynamic so escaped lambdas keep a sound CHA fallback.
            Map<AbstractInsnNode, LambdaLinks.ImplRef> lambdaLinks = LambdaLinks.analyze(mn, ownerInternal);
            registerLambdaImpls(mn, program);
            CFG cfg = buildCFG(mn, unsupportedOps, ownerInternal, lambdaLinks);
            if (cfg != null && !cfg.getBlocks().isEmpty()) {
                String sig = buildSignature(mn.desc);
                String returnType = parseReturnType(sig);
                Method method = new Method(mn.name, sig, cfg, TypeEnvironment.empty(), returnType);
                method.setAccessFlags(mn.access);
                method.setDeclaringClass(declaringClass);
                // Source parameter names feed the report's and the proof export's
                // precondition rendering ("n >= 1" rather than "arg0 >= 1"); skipped on
                // the plain verdict path, which never prints them.
                if (Boolean.getBoolean("bcterm.report")
                        || System.getProperty("bcterm.proofExport") != null)
                    method.setParamNamesBySlot(parameterNames(mn));
                if (!unsupportedOps.isEmpty()) {
                    method.markUnsupported("unmodelled opcodes: " + String.join(", ", unsupportedOps));
                    logger.fine("Method " + mn.name + mn.desc
                            + " marked UNKNOWN — " + method.getUnsupportedReason());
                }
                program.addMethod(method);
            }
        } catch (Exception e) {
            // Fail-safe (same principle as the unmodelled-opcode path above): a method
            // whose import crashes must NOT silently vanish from the program. A missing
            // method falls into the open-world assumption that it returns — so if it in
            // fact diverges, its callers would be proved terminating (a false YES). We
            // instead register it with a placeholder body, marked unsupported, so it is
            // reported UNKNOWN and skipped by the CLP/ITS exporters like any other
            // unsupported method.
            logger.warning("Method " + mn.name + mn.desc
                    + " marked UNKNOWN — import failed: " + e.getMessage());
            try {
                CFG placeholder = new CFG();
                placeholder.addBlock(new BasicBlock(0, new ArrayList<BytecodeInstruction>()));
                String sig = buildSignature(mn.desc);
                Method method = new Method(mn.name, sig, placeholder,
                        TypeEnvironment.empty(), parseReturnType(sig));
                method.setAccessFlags(mn.access);
                method.setDeclaringClass(declaringClass);
                method.markUnsupported("import failed: " + e.getClass().getSimpleName()
                        + (e.getMessage() != null ? ": " + e.getMessage() : ""));
                program.addMethod(method);
            } catch (Exception ignored) {
                logger.warning("Could not register failed-import method " + mn.name + mn.desc);
            }
        }
    }

    /**
     * Source-level names of the formal parameters, indexed by JVM local slot (so
     * {@code this} sits at slot 0 of an instance method, matching the report's
     * {@code argLabel} convention). Read from the {@code LocalVariableTable} ({@code -g})
     * first — among the several locals that may reuse a slot, the parameter is the entry
     * live from the method's first instruction (smallest {@code start}) — then filled from
     * the {@code MethodParameters} attribute ({@code -parameters}) for any slot the table
     * missed. The receiver of an instance method is named {@code this} as a last resort.
     * Returns {@code null} when no debug name is available (positional fallback). Called
     * only under {@code -Dbcterm.report}, where {@link #parseFlags} keeps the debug info.
     */
    private static String[] parameterNames(MethodNode mn) {
        boolean isStatic = (mn.access & Opcodes.ACC_STATIC) != 0;
        int paramSlots = (Type.getArgumentsAndReturnSizes(mn.desc) >> 2) - (isStatic ? 1 : 0);
        if (paramSlots <= 0) return null;
        String[] names = new String[paramSlots];
        boolean any = false;
        if (mn.localVariables != null) {
            Map<Integer, Integer> chosenStart = new java.util.HashMap<>();
            for (LocalVariableNode lv : mn.localVariables) {
                if (lv.index < 0 || lv.index >= paramSlots || lv.name == null) continue;
                int start = mn.instructions.indexOf(lv.start);
                Integer prev = chosenStart.get(lv.index);
                if (prev == null || start < prev) {
                    chosenStart.put(lv.index, start);
                    names[lv.index] = lv.name;
                    any = true;
                }
            }
        }
        if (mn.parameters != null && !mn.parameters.isEmpty()) {
            Type[] args = Type.getArgumentTypes(mn.desc);
            int slot = isStatic ? 0 : 1;
            for (int i = 0; i < args.length && i < mn.parameters.size(); i++) {
                ParameterNode p = mn.parameters.get(i);
                if (slot < paramSlots && names[slot] == null && p.name != null && !p.name.isEmpty()) {
                    names[slot] = p.name;
                    any = true;
                }
                slot += args[i].getSize();
            }
        }
        if (!isStatic && names[0] == null) { names[0] = "this"; any = true; }
        return any ? names : null;
    }

    // -------------------------------------------------------------------------
    // CFG construction — six phases
    // -------------------------------------------------------------------------

    /**
     * Register every closure built by a LambdaMetafactory {@code invokedynamic} in
     * {@code mn} under the SAM it implements, so a functional-interface call whose
     * receiver could not be pinned to one body still enumerates them (sound CHA
     * fallback for audit 1b). The SAM is the indy's produced interface + name +
     * erased descriptor ({@code bsmArgs[0]}); the body is the implementation handle.
     */
    private static void registerLambdaImpls(MethodNode mn, Program program) {
        for (AbstractInsnNode insn : mn.instructions) {
            if (!(insn instanceof InvokeDynamicInsnNode)) continue;
            InvokeDynamicInsnNode indy = (InvokeDynamicInsnNode) insn;
            if (!LambdaLinks.isLambdaFactory(indy)) continue;
            LambdaLinks.ImplRef impl = LambdaLinks.implOf(indy);
            if (impl == null || indy.bsmArgs.length == 0 || !(indy.bsmArgs[0] instanceof Type)) continue;
            String itf = Type.getReturnType(indy.desc).getInternalName();
            String samSig = buildSignature(((Type) indy.bsmArgs[0]).getDescriptor());
            String implKey = impl.ownerInternal + "." + impl.name + buildSignature(impl.jvmDesc);
            program.registerLambdaImpl(itf, indy.name, samSig, implKey);
        }
    }

    private static CFG buildCFG(MethodNode mn, Set<String> unsupportedOps, String ownerInternal,
            Map<AbstractInsnNode, LambdaLinks.ImplRef> lambdaLinks) {

        // Resolve the category-1/category-2 form of the ambiguous dup opcodes
        // (dup2 / dup_x2 / dup2_x1 / dup2_x2) from the verifier frames — only when one
        // is present (the analysis is otherwise skipped). A long/double is one element
        // in the abstract stack, so each form collapses to an element-level shuffle
        // (see StackShuffleInstruction). If the frames cannot be computed, the opcode
        // stays unmodelled (marked unsupported → UNKNOWN), which is sound.
        Frame<BasicValue>[] frames = computeFrames(mn, ownerInternal);

        // Phase 1 — identify jump-target labels (and exception-handler labels, which
        // are block leaders too even though no jump instruction targets them)
        IdentityHashMap<LabelNode, Boolean> jumpTargets = new IdentityHashMap<>();
        for (AbstractInsnNode insn : mn.instructions) {
            if (insn instanceof JumpInsnNode) {
                jumpTargets.put(((JumpInsnNode) insn).label, Boolean.TRUE);
            } else if (isSwitch(insn)) {
                for (LabelNode lbl : switchLabels(insn)) jumpTargets.put(lbl, Boolean.TRUE);
            }
        }
        if (mn.tryCatchBlocks != null) {
            for (TryCatchBlockNode tcb : mn.tryCatchBlocks) {
                jumpTargets.put(tcb.handler, Boolean.TRUE);
            }
        }

        // Phase 2 — partition instruction stream into raw blocks
        List<List<AbstractInsnNode>> rawBlocks = new ArrayList<>();
        IdentityHashMap<LabelNode, Integer> labelToIdx = new IdentityHashMap<>();
        // Maps each ASM instruction to the raw-block index it lands in — used to
        // wire exceptional edges from a throwing instruction to its handler block.
        IdentityHashMap<AbstractInsnNode, Integer> insnToRawBlock = new IdentityHashMap<>();
        List<AbstractInsnNode> current = new ArrayList<>();
        rawBlocks.add(current);

        for (AbstractInsnNode insn : mn.instructions) {
            if (insn instanceof LineNumberNode || insn instanceof FrameNode) continue;

            if (insn instanceof LabelNode) {
                LabelNode label = (LabelNode) insn;
                if (jumpTargets.containsKey(label)) {
                    if (!current.isEmpty()) {
                        current = new ArrayList<>();
                        rawBlocks.add(current);
                    }
                    labelToIdx.put(label, rawBlocks.size() - 1);
                }
                continue;
            }

            boolean isTrivialSuperInit = (insn instanceof MethodInsnNode)
                    && "java/lang/Object".equals(((MethodInsnNode) insn).owner)
                    && "<init>".equals(((MethodInsnNode) insn).name);
            // invokedynamic is modelled as a (synthetic) call too, so it must obey the
            // same one-call-per-block split as the invoke* opcodes.
            boolean isCallBoundary = (insn instanceof MethodInsnNode && !isTrivialSuperInit)
                    || insn instanceof InvokeDynamicInsnNode;
            if (isCallBoundary && !current.isEmpty()) {
                current = new ArrayList<>();
                rawBlocks.add(current);
            }

            current.add(insn);
            insnToRawBlock.put(insn, rawBlocks.size() - 1);

            if (insn instanceof JumpInsnNode || isReturnOrThrow(insn) || isSwitch(insn)) {
                current = new ArrayList<>();
                rawBlocks.add(current);
            }
        }

        while (!rawBlocks.isEmpty() && rawBlocks.get(rawBlocks.size() - 1).isEmpty()) {
            rawBlocks.remove(rawBlocks.size() - 1);
        }
        if (rawBlocks.isEmpty()) return null;

        // Phase 3 — analyse branches: edges + condition prefixes
        BytecodeInstruction[] prefix = new BytecodeInstruction[rawBlocks.size()];
        boolean[] ambiguous = new boolean[rawBlocks.size()];
        // Per conditional edge (fromIdx → toIdx) the test it should carry. Kept for
        // EVERY conditional edge, even when prefix[to] is dropped as `ambiguous`
        // (two predecessors with different guards — short-circuit &&/||). Such a
        // join would otherwise leave each predecessor's operands unconsumed, giving
        // the merge inconsistent stack depths; Phase 5b splits a per-edge bridge
        // carrying this guard so every edge consumes its own operands.
        Map<Integer, Map<Integer, BytecodeInstruction>> edgeGuards = new LinkedHashMap<>();
        Map<Integer, List<Integer>> cfgEdges = new LinkedHashMap<>();

        for (int i = 0; i < rawBlocks.size(); i++) {
            List<AbstractInsnNode> raw = rawBlocks.get(i);
            if (raw.isEmpty()) continue;

            AbstractInsnNode last = raw.get(raw.size() - 1);
            if (isSwitch(last)) {
                // A switch pops the int selector (modelled as a pop in translate) and
                // branches to one case label or the default — a multi-way GOTO. Edges
                // to every distinct target; the selector value is not tracked, so each
                // case is reachable (a sound over-approximation).
                for (LabelNode lbl : switchLabels(last)) {
                    int t = labelToIdx.getOrDefault(lbl, -1);
                    if (t >= 0) addEdge(cfgEdges, i, t);
                }
                continue;
            }
            if (!(last instanceof JumpInsnNode)) {
                if (!isReturnOrThrow(last) && i + 1 < rawBlocks.size()) {
                    addEdge(cfgEdges, i, i + 1);
                }
                continue;
            }

            JumpInsnNode jump = (JumpInsnNode) last;
            int targetIdx = labelToIdx.getOrDefault(jump.label, -1);
            int fallIdx = (i + 1 < rawBlocks.size()) ? i + 1 : -1;

            switch (last.getOpcode()) {
                case Opcodes.GOTO:
                    if (targetIdx >= 0) addEdge(cfgEdges, i, targetIdx);
                    break;
                case Opcodes.IFNULL:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfEqOfTypeInstruction(ConditionalOperand.NULL_REFERENCE),
                            new IfNeOfTypeInstruction(ConditionalOperand.NULL_REFERENCE));
                    break;
                case Opcodes.IFNONNULL:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(ConditionalOperand.NULL_REFERENCE),
                            new IfEqOfTypeInstruction(ConditionalOperand.NULL_REFERENCE));
                    break;
                case Opcodes.IFEQ:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfEqOfTypeInstruction(ConditionalOperand.INT_ZERO),
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_ZERO));
                    break;
                case Opcodes.IFNE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_ZERO),
                            new IfEqOfTypeInstruction(ConditionalOperand.INT_ZERO));
                    break;
                case Opcodes.IF_ICMPEQ:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.EQ),
                            new IfCmpInstruction(IfCmpInstruction.Op.NE));
                    break;
                case Opcodes.IF_ICMPNE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.NE),
                            new IfCmpInstruction(IfCmpInstruction.Op.EQ));
                    break;
                case Opcodes.IF_ICMPLT:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.LT),
                            new IfCmpInstruction(IfCmpInstruction.Op.GE));
                    break;
                case Opcodes.IF_ICMPGE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.GE),
                            new IfCmpInstruction(IfCmpInstruction.Op.LT));
                    break;
                case Opcodes.IF_ICMPGT:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.GT),
                            new IfCmpInstruction(IfCmpInstruction.Op.LE));
                    break;
                case Opcodes.IF_ICMPLE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.LE),
                            new IfCmpInstruction(IfCmpInstruction.Op.GT));
                    break;
                // Reference-identity compares pop two refs (like if_icmp). Reusing
                // IfCmpInstruction is stack-faithful (pop 2, type-agnostic in every
                // analysis) AND path-length-sound: EQ emits the equality SI=SI,
                // which holds because identity-equal references denote the SAME
                // object, hence equal path-length; NE emits nothing (neutral), sound
                // because distinct objects say nothing about their lengths. So the
                // equal edge carries EQ, the not-equal edge carries the neutral NE —
                // exactly the if_icmpeq/ne wiring. (Previously these fell through to
                // the GOTO default, which added both edges WITHOUT popping the two
                // operands → stack desync.)
                case Opcodes.IF_ACMPEQ:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.EQ),
                            new IfCmpInstruction(IfCmpInstruction.Op.NE));
                    break;
                case Opcodes.IF_ACMPNE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.NE),
                            new IfCmpInstruction(IfCmpInstruction.Op.EQ));
                    break;
                // Single-operand integer compare-to-zero. Stack-faithful 1-operand
                // pop. IFGT/IFLE additionally carry the strict-positive guard
                // ({@code i > 0} → path-length {@code ≥ 1}) onto the loop-continue
                // edge (INT_POSITIVE), which makes a down-counter rankable; the
                // complementary edge stays neutral. IFLT/IFGE remain neutral (their
                // {@code < 0}/{@code ≥ 0} bounds need the integer-sign handling not
                // yet modelled).
                case Opcodes.IFGT:   // taken edge: i > 0 ; fall edge: i ≤ 0
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_POSITIVE),
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_NONPOSITIVE));
                    break;
                case Opcodes.IFLE:   // taken edge: i ≤ 0 ; fall edge: i > 0
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_NONPOSITIVE),
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_POSITIVE));
                    break;
                case Opcodes.IFLT:
                case Opcodes.IFGE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_ZERO),
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_ZERO));
                    break;
                default:
                    // Only jsr/ret reach here now (every if* opcode is modelled
                    // above). jsr pushes a return address the abstraction cannot
                    // track, so the GOTO fall-back leaves the stack unmodelled —
                    // a known residual hole (C4), rare in modern bytecode.
                    logger.fine("Conditional opcode " + last.getOpcode() + " treated as GOTO");
                    if (targetIdx >= 0) addEdge(cfgEdges, i, targetIdx);
                    if (fallIdx >= 0) addEdge(cfgEdges, i, fallIdx);
                    break;
            }
        }

        // Phase 3b — exceptional edges (TOPLAS 2010 §5). For every try/catch region,
        // each instruction inside it that can throw gets an edge to the handler block
        // (the article's `catch` entry). The handler's stack is reset to the single
        // exception slot by the prepended CatchInstruction (Phase 4). This makes a
        // catch-retry loop visible to termination analysis instead of dropping the
        // handler as dead code. A later null-pointer analysis prunes the edges of
        // instructions proven not to throw (the article's precision step).
        Set<Integer> handlerRawIdx = new java.util.HashSet<>();
        if (mn.tryCatchBlocks != null) {
            for (TryCatchBlockNode tcb : mn.tryCatchBlocks) {
                Integer hIdx = labelToIdx.get(tcb.handler);
                if (hIdx == null) continue;
                handlerRawIdx.add(hIdx);
                for (AbstractInsnNode insn = tcb.start;
                        insn != null && insn != tcb.end; insn = insn.getNext()) {
                    if (!canThrow(insn)) continue;
                    // Type-aware pruning (TOPLAS §5): skip the edge when this catch
                    // type provably cannot catch any exception the instruction raises
                    // (e.g. a getfield's NPE vs catch (IOException)). Sound — see
                    // handlerCatches; open-typed instrs (invoke/athrow) keep the edge.
                    if (!handlerCatches(insn, tcb.type)) continue;
                    Integer src = insnToRawBlock.get(insn);
                    if (src != null && src.intValue() != hIdx.intValue()) {
                        addEdge(cfgEdges, src, hIdx);
                    }
                }
            }
        }

        // Phase 4 — translate raw ASM instructions to BCTerm BasicBlocks
        CFG cfg = new CFG();
        Map<Integer, BasicBlock> idxToBlock = new LinkedHashMap<>();

        for (int i = 0; i < rawBlocks.size(); i++) {
            List<AbstractInsnNode> raw = rawBlocks.get(i);
            List<BytecodeInstruction> bcInstrs = new ArrayList<>();

            // A handler block begins with `catch`: it resets the operand stack to
            // the single exception slot (TOPLAS 2010 §5), keeping the locals.
            if (handlerRawIdx.contains(i)) {
                bcInstrs.add(new CatchInstruction());
            }

            if (!ambiguous[i] && prefix[i] != null) {
                bcInstrs.add(prefix[i]);
            }

            for (int j = 0; j < raw.size(); j++) {
                AbstractInsnNode insn = raw.get(j);
                boolean isTerminator = (j == raw.size() - 1)
                        && (insn instanceof JumpInsnNode || isReturnOrThrow(insn));
                if (isTerminator) continue;
                if (isReturnOrThrow(insn)) continue;

                // Skip the aload_0 + invokespecial Object.<init> pair.
                if (insn.getOpcode() == Opcodes.ALOAD && ((VarInsnNode) insn).var == 0
                        && j + 1 < raw.size()) {
                    AbstractInsnNode next = raw.get(j + 1);
                    if (next instanceof MethodInsnNode) {
                        MethodInsnNode superInit = (MethodInsnNode) next;
                        if ("java/lang/Object".equals(superInit.owner) && "<init>".equals(superInit.name)) {
                            j++;
                            continue;
                        }
                    }
                }

                int op = insn.getOpcode();
                BytecodeInstruction translated;
                if (isAmbiguousDup(op)) {
                    translated = shuffleFor(op, frameBefore(frames, mn, insn));
                } else if (op == Opcodes.POP2) {
                    translated = pop2For(frameBefore(frames, mn, insn));
                } else {
                    translated = translate(insn);
                }
                if (translated != null) {
                    // Pin a functional-interface call to the closure body its receiver
                    // provably holds (audit 1b), so the resolver emits one precise
                    // divergent edge into lambda$X$N instead of the CHA sink.
                    LambdaLinks.ImplRef impl = lambdaLinks.get(insn);
                    if (impl != null && translated instanceof CallInstruction) {
                        ((CallInstruction) translated).setLambdaImpl(
                                impl.ownerInternal, impl.name, buildSignature(impl.jvmDesc));
                    }
                    bcInstrs.add(translated);
                } else if (insn.getOpcode() >= 0 && !isBenignNull(insn)) {
                    // A real opcode translate cannot model — record it so the method
                    // is marked unsupported rather than analysed on a corrupted model.
                    unsupportedOps.add(mnemonic(insn.getOpcode()));
                }
            }

            // A block with no path-length instruction is normally elided. But a block
            // that branches to ITSELF (an unconditional `goto` whose target is its own
            // leader — e.g. `4: goto 4`, or `while(true){}`) is an INFINITE LOOP: eliding
            // it silently drops the non-termination, unsoundly proving the method
            // terminating (A.<init> in the class-init example). Keep it as an empty
            // self-looping block so the identity self-loop survives (cTI reads b:-b as
            // non-terminating). A goto-only block has a single successor, so a self-edge
            // is its only edge — keeping it can never spuriously add a terminating path.
            boolean selfLoop = cfgEdges.containsKey(i) && cfgEdges.get(i).contains(i);
            if (!bcInstrs.isEmpty() || selfLoop) {
                BasicBlock bb = new BasicBlock(i + 1, bcInstrs);
                cfg.addBlock(bb);
                idxToBlock.put(i, bb);
            }
        }

        if (cfg.getBlocks().isEmpty()) {
            cfg.addBlock(new BasicBlock(1, new ArrayList<>()));
        }

        // Phase 5 — wire CFG edges
        for (Map.Entry<Integer, List<Integer>> entry : cfgEdges.entrySet()) {
            BasicBlock from = idxToBlock.get(entry.getKey());
            if (from == null) continue;
            for (int succIdx : entry.getValue()) {
                BasicBlock to = idxToBlock.get(succIdx);
                if (to != null) cfg.addEdge(from, to);
            }
        }

        // Phase 5b — split conflicting-guard conditional joins (short-circuit &&/||).
        // When a block is the conditional target of predecessors with DIFFERENT
        // guards, its prefix test was dropped (`ambiguous`), leaving each
        // predecessor's operands on the stack → the merge has inconsistent depths.
        // Restore balance: give each conditional edge its own bridge carrying that
        // edge's test, so every edge consumes its operands before the join.
        splitConflictingConditionalJoins(cfg, idxToBlock, edgeGuards, ambiguous, handlerRawIdx);

        // Phase 6 — normalize condition-prefixed join blocks
        normalizePrefixedJoins(cfg);

        // Phase 7 — null-pointer pruning (TOPLAS 2010 §5). Remove the exceptional
        // edge of any throwing instruction whose receiver is definitely non-null:
        // it cannot raise a NullPointerException, so its catch block is unreachable.
        // This is what lets Exc.main terminate (the article's result).
        if (!handlerRawIdx.isEmpty()) {
            java.util.Set<BasicBlock> handlerBlocks = new java.util.HashSet<BasicBlock>();
            for (Integer hi : handlerRawIdx) {
                BasicBlock hb = idxToBlock.get(hi);
                if (hb != null) handlerBlocks.add(hb);
            }
            boolean isStatic = (mn.access & Opcodes.ACC_STATIC) != 0;
            BytecodeNonNullAnalysis.pruneCatchEdges(cfg, handlerBlocks, 0, isStatic);
        }

        return cfg;
    }

    /**
     * Restores operand-stack balance at conditional joins whose prefix test was
     * dropped because two predecessors carried different guards (short-circuit
     * {@code &&}/{@code ||} merges, e.g. {@code for (…; i<=n && it!=null; …)}). For
     * each such join the prefix was elided, so each conditional predecessor's
     * compare operands were never consumed and the edges reach the join at
     * different depths. We insert one bridge block per conditional edge carrying
     * that edge's own test (e.g. {@code if_icmpgt} on one edge, {@code ifeq null}
     * on the other), so every edge consumes its operands and the join is reached at
     * a single, consistent depth — the same edge-split {@link #normalizePrefixedJoins}
     * applies to surviving same-guard prefixes.
     */
    private static void splitConflictingConditionalJoins(
            CFG cfg, Map<Integer, BasicBlock> idxToBlock,
            Map<Integer, Map<Integer, BytecodeInstruction>> edgeGuards,
            boolean[] ambiguous, Set<Integer> handlerRawIdx) {
        int nextId = 0;
        for (BasicBlock b : cfg.getBlocks()) nextId = Math.max(nextId, b.getId());
        nextId++;

        for (Map.Entry<Integer, Map<Integer, BytecodeInstruction>> e : edgeGuards.entrySet()) {
            int toIdx = e.getKey();
            if (toIdx < 0 || toIdx >= ambiguous.length || !ambiguous[toIdx]) continue;
            // A handler entry resets the stack via CatchInstruction; its incoming
            // edges are exceptional, not the conditional operands — never bridge it.
            if (handlerRawIdx.contains(toIdx)) continue;
            BasicBlock join = idxToBlock.get(toIdx);
            if (join == null) continue;

            for (Map.Entry<Integer, BytecodeInstruction> ge : e.getValue().entrySet()) {
                BasicBlock pred = idxToBlock.get(ge.getKey());
                if (pred == null) continue;
                Set<BasicBlock> succs = cfg.getEdges().get(pred);
                if (succs == null || !succs.contains(join)) continue;

                List<BytecodeInstruction> bridgeInstrs = new ArrayList<>();
                bridgeInstrs.add(ge.getValue());
                BasicBlock bridge = new BasicBlock(nextId++, bridgeInstrs);
                cfg.addBlock(bridge);
                succs.remove(join);
                succs.add(bridge);
                cfg.addEdge(bridge, join);
            }
        }
    }

    private static void normalizePrefixedJoins(CFG cfg) {
        int nextId = 0;
        for (BasicBlock b : cfg.getBlocks()) nextId = Math.max(nextId, b.getId());
        nextId++;

        List<BasicBlock> snapshot = new ArrayList<>(cfg.getBlocks());
        for (BasicBlock join : snapshot) {
            List<BytecodeInstruction> instrs = join.getInstructions();
            if (instrs.isEmpty()) continue;
            BytecodeInstruction first = instrs.get(0);
            if (!(first instanceof IfEqOfTypeInstruction)
                    && !(first instanceof IfNeOfTypeInstruction)
                    && !(first instanceof IfCmpInstruction)) {
                continue;
            }

            List<BasicBlock> conditionalPreds = new ArrayList<>();
            List<BasicBlock> allPreds = new ArrayList<>();
            for (Map.Entry<BasicBlock, Set<BasicBlock>> e : cfg.getEdges().entrySet()) {
                if (e.getValue().contains(join)) {
                    allPreds.add(e.getKey());
                    if (e.getValue().size() > 1) {
                        conditionalPreds.add(e.getKey());
                    }
                }
            }
            if (allPreds.size() <= 1) continue;
            if (conditionalPreds.isEmpty()) continue;

            // BasicBlock.getInstructions() now returns an unmodifiable list — build
            // a fresh block without the prefix and swap it in.
            List<BytecodeInstruction> withoutPrefix = new ArrayList<>(instrs);
            withoutPrefix.remove(0);
            BasicBlock newJoin = new BasicBlock(join.getId(), withoutPrefix);

            // Replace join in blocks list, edges keys, and edges values.
            replaceBlock(cfg, join, newJoin);

            for (BasicBlock condPred : conditionalPreds) {
                List<BytecodeInstruction> bridgeInstrs = new ArrayList<>();
                bridgeInstrs.add(first);
                BasicBlock bridge = new BasicBlock(nextId++, bridgeInstrs);
                cfg.addBlock(bridge);

                Set<BasicBlock> succs = cfg.getEdges().get(condPred);
                succs.remove(newJoin);
                succs.add(bridge);
                cfg.addEdge(bridge, newJoin);
            }
        }
    }

    /**
     * Swaps {@code oldBlock} for {@code newBlock} in the CFG, preserving
     * incoming and outgoing edges. The new block is appended (we cannot
     * reorder the unmodifiable backing list cheaply), and the old block is
     * removed from all edge maps.
     */
    private static void replaceBlock(CFG cfg, BasicBlock oldBlock, BasicBlock newBlock) {
        // Snapshot edges referencing oldBlock
        Set<BasicBlock> outgoing = cfg.getEdges().getOrDefault(oldBlock, java.util.Collections.emptySet());
        List<BasicBlock> outSnap = new ArrayList<>(outgoing);
        List<BasicBlock> incoming = new ArrayList<>();
        for (Map.Entry<BasicBlock, Set<BasicBlock>> e : cfg.getEdges().entrySet()) {
            if (e.getValue().contains(oldBlock)) incoming.add(e.getKey());
        }

        cfg.addBlock(newBlock);

        // Re-wire outgoing
        cfg.getEdges().get(oldBlock).clear();
        for (BasicBlock dst : outSnap) {
            cfg.addEdge(newBlock, dst);
        }
        // Re-wire incoming
        for (BasicBlock pred : incoming) {
            Set<BasicBlock> ps = cfg.getEdges().get(pred);
            ps.remove(oldBlock);
            ps.add(newBlock);
        }
    }

    // -------------------------------------------------------------------------
    // Helpers — CFG wiring
    // -------------------------------------------------------------------------

    private static void connectConditional(
            Map<Integer, List<Integer>> edges,
            BytecodeInstruction[] prefix, boolean[] ambiguous,
            Map<Integer, Map<Integer, BytecodeInstruction>> edgeGuards,
            int from, int targetIdx, int fallIdx,
            BytecodeInstruction condTarget, BytecodeInstruction condFall) {
        if (targetIdx >= 0) {
            assignPrefix(prefix, ambiguous, targetIdx, condTarget);
            recordEdgeGuard(edgeGuards, from, targetIdx, condTarget);
            addEdge(edges, from, targetIdx);
        }
        if (fallIdx >= 0) {
            assignPrefix(prefix, ambiguous, fallIdx, condFall);
            recordEdgeGuard(edgeGuards, from, fallIdx, condFall);
            addEdge(edges, from, fallIdx);
        }
    }

    private static void recordEdgeGuard(Map<Integer, Map<Integer, BytecodeInstruction>> edgeGuards,
                                        int from, int to, BytecodeInstruction guard) {
        edgeGuards.computeIfAbsent(to, k -> new LinkedHashMap<>()).put(from, guard);
    }

    private static void assignPrefix(BytecodeInstruction[] prefix, boolean[] ambiguous,
                                     int idx, BytecodeInstruction cond) {
        if (ambiguous[idx]) return;
        if (prefix[idx] == null) {
            prefix[idx] = cond;
        } else if (!sameGuard(prefix[idx], cond)) {
            // Conflicting guards from different predecessors: drop (sound).
            ambiguous[idx] = true;
            prefix[idx] = null;
        }
        // Same guard from two predecessors (e.g. the body of while (x>0 || y>0),
        // reached from both compare-to-zero edges, each tagged "pushed value > 0"):
        // keep it. Both predecessors establish the same stack-top condition — exactly
        // the disjunctive loop guard — so the prefix stays sound.
    }

    /** Whether two conditional guard instructions assert the same stack-top condition. */
    private static boolean sameGuard(BytecodeInstruction a, BytecodeInstruction b) {
        if (a instanceof IfNeOfTypeInstruction && b instanceof IfNeOfTypeInstruction)
            return ((IfNeOfTypeInstruction) a).getOperand() == ((IfNeOfTypeInstruction) b).getOperand();
        if (a instanceof IfEqOfTypeInstruction && b instanceof IfEqOfTypeInstruction)
            return ((IfEqOfTypeInstruction) a).getOperand() == ((IfEqOfTypeInstruction) b).getOperand();
        if (a instanceof IfCmpInstruction && b instanceof IfCmpInstruction)
            return ((IfCmpInstruction) a).getOp() == ((IfCmpInstruction) b).getOp();
        return false;
    }

    private static void addEdge(Map<Integer, List<Integer>> edges, int from, int to) {
        edges.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
    }

    // -------------------------------------------------------------------------
    // Opcode translation
    // -------------------------------------------------------------------------

    private static BytecodeInstruction translate(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        switch (op) {
            case Opcodes.ILOAD: case Opcodes.LLOAD: case Opcodes.FLOAD:
            case Opcodes.DLOAD: case Opcodes.ALOAD:
                return new LoadInstruction(((VarInsnNode) insn).var);

            case Opcodes.ISTORE: case Opcodes.LSTORE: case Opcodes.FSTORE:
            case Opcodes.DSTORE: case Opcodes.ASTORE:
                return new StoreInstruction(((VarInsnNode) insn).var);

            case Opcodes.IINC: {
                IincInsnNode inc = (IincInsnNode) insn;
                return new IncInstruction(inc.var, inc.incr);
            }

            case Opcodes.ACONST_NULL: return new ConstInstruction();
            case Opcodes.ICONST_M1:   return new ConstInstruction(-1);
            case Opcodes.ICONST_0:    return new ConstInstruction(0);
            case Opcodes.ICONST_1:    return new ConstInstruction(1);
            case Opcodes.ICONST_2:    return new ConstInstruction(2);
            case Opcodes.ICONST_3:    return new ConstInstruction(3);
            case Opcodes.ICONST_4:    return new ConstInstruction(4);
            case Opcodes.ICONST_5:    return new ConstInstruction(5);
            // Long constants are integers under the no-wrap idealisation, so their
            // path length is the value itself (Def 24). Float/double constants have
            // no meaningful path length (IEEE rounding is not modelled), so they
            // push a free scalar — pinning them to a fixed value would be a false
            // equality (audit U2: e.g. modelling -1e9f as length 1 manufactures a
            // spurious decrease in `j = (int)(j - (-1e9f))`).
            case Opcodes.LCONST_0:    return new ConstInstruction(0);
            case Opcodes.LCONST_1:    return new ConstInstruction(1);
            case Opcodes.FCONST_0:
            case Opcodes.DCONST_0:
            case Opcodes.FCONST_1:
            case Opcodes.DCONST_1:
            case Opcodes.FCONST_2:    return ConstInstruction.free();
            case Opcodes.BIPUSH:
            case Opcodes.SIPUSH:      return new ConstInstruction(((IntInsnNode) insn).operand);
            case Opcodes.LDC: {
                Object cst = ((LdcInsnNode) insn).cst;
                if (cst instanceof Integer) return new ConstInstruction((Integer) cst);
                // A long literal is an integer value (no-wrap): push it as such.
                if (cst instanceof Long) return new ConstInstruction((int) (long) (Long) cst);
                // A float/double literal: no path length → push a free scalar.
                if (cst instanceof Float || cst instanceof Double) return ConstInstruction.free();
                // A String/Class constant: a non-null object reference, so `new`
                // (path length 1) is the correct leaf value. Keeps the stack depth
                // correct (the reference is pushed).
                return new NewInstruction("constant");
            }

            case Opcodes.NEW:
                return new NewInstruction(((TypeInsnNode) insn).desc);   // internal name (qualified identity, B.1)
            case Opcodes.DUP:
                return new DupInstruction();
            case Opcodes.POP:
                return new PopInstruction(1);
            // POP2 is width-ambiguous: form2 drops ONE category-2 value (a single
            // element in the abstract stack), form1 drops two category-1 values. It is
            // frame-resolved in the block builder (see pop2For), exactly like the
            // category-2-capable dup opcodes — not translated here. Modelling it as a
            // fixed two-slot pop over-popped a single long/double, desyncing the stack.

            // nop: no operand, no effect — a deliberate skip (added to isBenignNull
            // so it is not mis-reported as an unmodelled opcode).
            case Opcodes.NOP:
                return null;

            // ineg/lneg/fneg/dneg: unary numeric negation (pop 1, push 1).
            case Opcodes.INEG: case Opcodes.LNEG:
            case Opcodes.FNEG: case Opcodes.DNEG:
                return new NegInstruction();

            // Element-level operand-stack shuffles. swap and dup_x1 operate only on
            // category-1 values (JVM spec), so they are width-unambiguous and handled
            // here. The category-2-capable forms (dup2 / dup_x2 / dup2_x1 / dup2_x2)
            // are resolved from verifier frame sizes in Phase 4 (see shuffleFor).
            case Opcodes.SWAP:
                return new StackShuffleInstruction(StackShuffleInstruction.Kind.SWAP);
            case Opcodes.DUP_X1:
                return new StackShuffleInstruction(StackShuffleInstruction.Kind.DUP_X1);

            // tableswitch / lookupswitch — pop the int selector; the N-way branch is
            // wired in the CFG (Phase 1/2/3). Modelled as a 1-slot pop, like the if*
            // operand consumption.
            case Opcodes.TABLESWITCH:
            case Opcodes.LOOKUPSWITCH:
                return new PopInstruction(1);

            // monitorenter / monitorexit (synchronized): pop the lock reference; no
            // path-length effect on the rest of the frame. The exceptional monitorexit
            // on the synchronized region's implicit handler is wired by the try/catch
            // machinery like any other throwing region.
            case Opcodes.MONITORENTER:
            case Opcodes.MONITOREXIT:
                return new PopInstruction(1);

            case Opcodes.GETFIELD: {
                FieldInsnNode f = (FieldInsnNode) insn;
                return new GetFieldInstruction(f.name, fieldKind(f.desc));
            }
            case Opcodes.PUTFIELD:
                return new PutFieldInstruction(((FieldInsnNode) insn).name);

            case Opcodes.GETSTATIC: {
                FieldInsnNode f = (FieldInsnNode) insn;
                return new GetStaticInstruction("prim".equals(fieldKind(f.desc)), f.owner, f.name, f.desc);  // internal name (B.1)
            }
            case Opcodes.PUTSTATIC: {
                FieldInsnNode f = (FieldInsnNode) insn;
                return new PutStaticInstruction(f.owner, f.name);   // internal name (B.1)
            }

            // Arrays — Spoto-Mesnard-Payet TOPLAS 2010, footnote 2: an array's
            // path-length is its length.
            case Opcodes.ARRAYLENGTH:
                return new ArrayLengthInstruction();
            case Opcodes.NEWARRAY:        // primitive element array
            case Opcodes.ANEWARRAY:       // reference element array
                return new NewArrayInstruction(1);
            case Opcodes.MULTIANEWARRAY:
                return new NewArrayInstruction(((MultiANewArrayInsnNode) insn).dims);
            case Opcodes.IALOAD: case Opcodes.LALOAD: case Opcodes.FALOAD:
            case Opcodes.DALOAD: case Opcodes.BALOAD: case Opcodes.CALOAD:
            case Opcodes.SALOAD:
                return new ArrayLoadInstruction(false);
            case Opcodes.AALOAD:
                return new ArrayLoadInstruction(true);
            case Opcodes.IASTORE: case Opcodes.LASTORE: case Opcodes.FASTORE:
            case Opcodes.DASTORE: case Opcodes.BASTORE: case Opcodes.CASTORE:
            case Opcodes.SASTORE:
                return new ArrayStoreInstruction(false);
            case Opcodes.AASTORE:
                return new ArrayStoreInstruction(true);

            // checkcast / instanceof: net-zero stack effect (pop a reference, push
            // the same reference resp. a 0/1 int). Dropping them keeps the stack
            // depth consistent and is sound for path-length — see isBenignNull.
            case Opcodes.CHECKCAST:
            case Opcodes.INSTANCEOF:
                return null;

            // Integer and long arithmetic is exact (no-wrap idealisation), so it
            // maps to the path-length-precise denotations. Float/double arithmetic
            // does NOT — IEEE rounding breaks the integer denotation (audit U2:
            // modelling fsub as exact integer subtraction lets `j - (-1e9f)` look
            // like a decrease), so it is left a free result via the opaque op.
            case Opcodes.IADD: case Opcodes.LADD:
                return new AddInstruction();
            case Opcodes.ISUB: case Opcodes.LSUB:
                return new SubInstruction();
            case Opcodes.IMUL: case Opcodes.LMUL:
                return new MulInstruction();
            case Opcodes.IDIV: case Opcodes.LDIV:
                return new DivInstruction();
            case Opcodes.FADD: case Opcodes.DADD:
            case Opcodes.FSUB: case Opcodes.DSUB:
            case Opcodes.FMUL: case Opcodes.DMUL:
            case Opcodes.FDIV: case Opcodes.DDIV:
                return new OpaqueIntOpInstruction("fp");
            case Opcodes.ISHL: case Opcodes.LSHL:
                return new ShlInstruction();
            case Opcodes.ISHR: case Opcodes.LSHR:
                return new ShrInstruction();
            case Opcodes.IUSHR: case Opcodes.LUSHR:
                return new OpaqueIntOpInstruction("ushr");
            case Opcodes.IREM: case Opcodes.LREM:
            case Opcodes.FREM: case Opcodes.DREM:
                return new OpaqueIntOpInstruction("rem");
            case Opcodes.IAND: case Opcodes.LAND:
                return new OpaqueIntOpInstruction("and");
            case Opcodes.IOR: case Opcodes.LOR:
                return new OpaqueIntOpInstruction("or");
            case Opcodes.IXOR: case Opcodes.LXOR:
                return new OpaqueIntOpInstruction("xor");

            // lcmp / fcmpl / fcmpg / dcmpl / dcmpg: pop two category-2 numbers,
            // push the three-valued comparison result (-1 / 0 / 1). A finite,
            // path-length-free int, exactly like the opaque binary ops above.
            case Opcodes.LCMP:
            case Opcodes.FCMPL: case Opcodes.FCMPG:
            case Opcodes.DCMPL: case Opcodes.DCMPG:
                return new OpaqueIntOpInstruction("cmp");

            // Numeric conversions. i2l is the only exact, value-preserving one
            // (int → long widens within the no-wrap idealisation), so it is a sound
            // identity — like checkcast (see isBenignNull). Every other conversion
            // is opaque (audit U2): floating-point crossings have no path length,
            // and the narrowing integer casts l2i/i2b/i2c/i2s truncate (wrap), so
            // treating them as the identity is unsound (`(byte)(i - 256) == (byte)i`
            // would manufacture a spurious decrease). They leave the result free.
            case Opcodes.I2L:
                return null;
            case Opcodes.I2F: case Opcodes.I2D:
            case Opcodes.L2I: case Opcodes.L2F: case Opcodes.L2D:
            case Opcodes.F2I: case Opcodes.F2L: case Opcodes.F2D:
            case Opcodes.D2I: case Opcodes.D2L: case Opcodes.D2F:
            case Opcodes.I2B: case Opcodes.I2C: case Opcodes.I2S:
                return new OpaqueUnaryInstruction(mnemonic(op));

            case Opcodes.INVOKEVIRTUAL:
            case Opcodes.INVOKESPECIAL:
            case Opcodes.INVOKESTATIC:
            case Opcodes.INVOKEINTERFACE: {
                MethodInsnNode m = (MethodInsnNode) insn;
                // Object.<init>()V has no path-length effect but DOES consume its receiver
                // (one slot, no args). Modelling it as a no-op skip left a phantom reference
                // on the abstract stack for an UNPAIRED call — an explicit `new Object()`
                // compiles to `new/dup/invokespecial Object.<init>`, where the peephole below
                // does not fire — desyncing the stack and spuriously linking later operands
                // through transitive pair-sharing. Pop the receiver. (The common
                // `aload_0; invokespecial Object.<init>` super() form is cancelled as a
                // balanced push/pop pair earlier in the block builder, so it never reaches here.)
                if ("java/lang/Object".equals(m.owner) && "<init>".equals(m.name))
                    return new PopInstruction(1);
                String callStr = m.owner + "." + m.name + buildSignature(m.desc);   // internal owner (B.1)
                boolean virtual = op == Opcodes.INVOKEVIRTUAL || op == Opcodes.INVOKEINTERFACE;
                return new CallInstruction(callStr, op == Opcodes.INVOKESTATIC, virtual);
            }

            case Opcodes.INVOKEDYNAMIC: {
                // invokedynamic builds a value from the captured operands — a lambda/
                // method-reference closure (LambdaMetafactory) or a concatenated string
                // (StringConcatFactory) — then TERMINATES; the functional-interface body
                // runs at its own later invocation, not here. Model it as a synthetic
                // static call carrying the call-site MethodType: it pops exactly the
                // captured args and pushes the result, which conservatively shares with
                // the reference actuals (the closure captures them — see applyCall). The
                // "$Indy" owner resolves to no loaded method, so it is an open-world
                // terminating call (no divergent clause), exactly like a library call.
                InvokeDynamicInsnNode indy = (InvokeDynamicInsnNode) insn;
                return new CallInstruction("$Indy." + indy.name + buildSignature(indy.desc), true);
            }

            default:
                if (op >= 0) logger.fine("Skipping unsupported opcode " + op);
                return null;
        }
    }

    /** The dup opcodes whose category-1/category-2 form needs a verifier frame to resolve. */
    private static boolean isAmbiguousDup(int op) {
        return op == Opcodes.DUP_X2 || op == Opcodes.DUP2
                || op == Opcodes.DUP2_X1 || op == Opcodes.DUP2_X2;
    }

    /**
     * Verifier frames (operand-stack value sizes) for {@code mn}, computed only when a
     * width-ambiguous opcode is present (a category-2-capable {@code dup*} or {@code pop2});
     * {@code null} otherwise or when the dataflow fails (then the opcode stays unmodelled →
     * UNKNOWN, which is sound). {@link BasicInterpreter} gives long/double a value of
     * {@link BasicValue#getSize() size} 2.
     */
    private static Frame<BasicValue>[] computeFrames(MethodNode mn, String ownerInternal) {
        boolean needsFrame = false;
        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            int op = insn.getOpcode();
            if (isAmbiguousDup(op) || op == Opcodes.POP2) { needsFrame = true; break; }
        }
        if (!needsFrame) return null;
        try {
            return new Analyzer<BasicValue>(new BasicInterpreter()).analyze(ownerInternal, mn);
        } catch (AnalyzerException e) {
            logger.fine("Frame analysis failed for " + mn.name + mn.desc
                    + " — dup2/dup_x2 left unsupported: " + e.getMessage());
            return null;
        }
    }

    /** The frame on entry to {@code insn} (its operand stack before execution), or {@code null}. */
    private static Frame<BasicValue> frameBefore(Frame<BasicValue>[] frames, MethodNode mn,
            AbstractInsnNode insn) {
        if (frames == null) return null;
        int idx = mn.instructions.indexOf(insn);
        return idx >= 0 && idx < frames.length ? frames[idx] : null;
    }

    /**
     * Resolves an ambiguous dup opcode to its element-level shuffle, given the frame
     * before it. A category-2 (size-2) value is one element in the abstract stack, so
     * each JVM form collapses accordingly (e.g. {@code dup2} of a {@code long} is a plain
     * {@code dup}; {@code dup_x2} over a {@code long} is {@code dup_x1}). Returns
     * {@code null} when the frame is unavailable — the opcode is then left unsupported.
     */
    private static BytecodeInstruction shuffleFor(int op, Frame<BasicValue> frame) {
        if (frame == null) return null;
        int sp = frame.getStackSize();
        int size1 = sp >= 1 ? frame.getStack(sp - 1).getSize() : 1;   // top value's category
        int size2 = sp >= 2 ? frame.getStack(sp - 2).getSize() : 1;   // the value below it
        switch (op) {
            case Opcodes.DUP_X2:
                // form2 (value below top is category-2) → dup_x1; form1 (three cat-1) → dup_x2
                return new StackShuffleInstruction(size2 == 2
                        ? StackShuffleInstruction.Kind.DUP_X1 : StackShuffleInstruction.Kind.DUP_X2);
            case Opcodes.DUP2:
                // form2 (top is category-2, one value) → plain dup; form1 (two cat-1) → dup2
                return size1 == 2 ? new DupInstruction()
                        : new StackShuffleInstruction(StackShuffleInstruction.Kind.DUP2);
            case Opcodes.DUP2_X1:
                // form2 (top is category-2) → dup_x1; form1 (three cat-1) → dup2_x1
                return new StackShuffleInstruction(size1 == 2
                        ? StackShuffleInstruction.Kind.DUP_X1 : StackShuffleInstruction.Kind.DUP2_X1);
            case Opcodes.DUP2_X2:
                if (size1 == 2) {
                    // top is category-2 (dup one value); bury under 1 (cat-2) or 2 (two cat-1)
                    return new StackShuffleInstruction(size2 == 2
                            ? StackShuffleInstruction.Kind.DUP_X1 : StackShuffleInstruction.Kind.DUP_X2);
                }
                // top two are category-1 (dup two values); bury under 1 (cat-2) or 2 (two cat-1)
                int size3 = sp >= 3 ? frame.getStack(sp - 3).getSize() : 1;
                return new StackShuffleInstruction(size3 == 2
                        ? StackShuffleInstruction.Kind.DUP2_X1 : StackShuffleInstruction.Kind.DUP2_X2);
            default:
                return null;
        }
    }

    /**
     * Resolves {@code pop2} to its element-level pop, given the frame before it. {@code pop2}
     * has two forms: form2 discards ONE category-2 value (a {@code long}/{@code double} — a
     * single element in the abstract stack, where a cat-2 value occupies one slot), form1
     * discards two category-1 values. Returns {@code null} when the frame is unavailable —
     * the opcode is then left unsupported (UNKNOWN), which is sound, rather than guessing a
     * width and risking an over- or under-pop.
     */
    private static BytecodeInstruction pop2For(Frame<BasicValue> frame) {
        if (frame == null) return null;
        int sp = frame.getStackSize();
        int size1 = sp >= 1 ? frame.getStack(sp - 1).getSize() : 1;   // top value's category
        return new PopInstruction(size1 == 2 ? 1 : 2);
    }

    /**
     * Whether a {@code null} from {@link #translate} is a harmless skip rather than an
     * unmodelled opcode: {@code checkcast}/{@code instanceof} (net-zero on stack depth),
     * {@code nop}, and the value-preserving numeric conversions modelled as identity.
     * ({@code Object.<init>} is no longer skipped — it pops its receiver, see translate.)
     */
    private static boolean isBenignNull(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        // checkcast (pop ref / push same ref) and instanceof (pop ref / push 0/1)
        // are net-zero on stack depth; dropping them keeps the model consistent and
        // is a sound over-approximation for path-length.
        if (op == Opcodes.CHECKCAST || op == Opcodes.INSTANCEOF) return true;
        // nop carries no effect — translate returns null by design, not a gap.
        if (op == Opcodes.NOP) return true;
        // Numeric conversions (i2l, l2i, …) are modelled as identity on the abstract
        // value (translate returns null) — a deliberate skip, not an opcode gap.
        switch (op) {
            case Opcodes.I2L: case Opcodes.I2F: case Opcodes.I2D:
            case Opcodes.L2I: case Opcodes.L2F: case Opcodes.L2D:
            case Opcodes.F2I: case Opcodes.F2L: case Opcodes.F2D:
            case Opcodes.D2I: case Opcodes.D2L: case Opcodes.D2F:
            case Opcodes.I2B: case Opcodes.I2C: case Opcodes.I2S:
                return true;
            default:
                break;
        }
        return false;
    }

    /** Readable mnemonic for an opcode (for the unsupported-opcode report). */
    private static String mnemonic(int op) {
        switch (op) {
            case Opcodes.ARRAYLENGTH: return "arraylength";
            case Opcodes.NEWARRAY: return "newarray";
            case Opcodes.ANEWARRAY: return "anewarray";
            case Opcodes.MULTIANEWARRAY: return "multianewarray";
            case Opcodes.IALOAD: return "iaload";
            case Opcodes.LALOAD: return "laload";
            case Opcodes.FALOAD: return "faload";
            case Opcodes.DALOAD: return "daload";
            case Opcodes.AALOAD: return "aaload";
            case Opcodes.BALOAD: return "baload";
            case Opcodes.CALOAD: return "caload";
            case Opcodes.SALOAD: return "saload";
            case Opcodes.IASTORE: return "iastore";
            case Opcodes.LASTORE: return "lastore";
            case Opcodes.FASTORE: return "fastore";
            case Opcodes.DASTORE: return "dastore";
            case Opcodes.AASTORE: return "aastore";
            case Opcodes.BASTORE: return "bastore";
            case Opcodes.CASTORE: return "castore";
            case Opcodes.SASTORE: return "sastore";
            case Opcodes.CHECKCAST: return "checkcast";
            case Opcodes.INSTANCEOF: return "instanceof";
            case Opcodes.LDC: return "ldc";
            case Opcodes.GETSTATIC: return "getstatic";
            case Opcodes.PUTSTATIC: return "putstatic";
            case Opcodes.SWAP: return "swap";
            case Opcodes.DUP_X1: return "dup_x1";
            case Opcodes.DUP_X2: return "dup_x2";
            case Opcodes.DUP2: return "dup2";
            case Opcodes.DUP2_X1: return "dup2_x1";
            case Opcodes.DUP2_X2: return "dup2_x2";
            case Opcodes.INEG: return "ineg";
            case Opcodes.LNEG: return "lneg";
            case Opcodes.FNEG: return "fneg";
            case Opcodes.DNEG: return "dneg";
            case Opcodes.LCMP: return "lcmp";
            case Opcodes.FCMPL: return "fcmpl";
            case Opcodes.FCMPG: return "fcmpg";
            case Opcodes.DCMPL: return "dcmpl";
            case Opcodes.DCMPG: return "dcmpg";
            case Opcodes.MONITORENTER: return "monitorenter";
            case Opcodes.MONITOREXIT: return "monitorexit";
            case Opcodes.TABLESWITCH: return "tableswitch";
            case Opcodes.LOOKUPSWITCH: return "lookupswitch";
            case Opcodes.I2L: case Opcodes.I2F: case Opcodes.I2D:
            case Opcodes.L2I: case Opcodes.L2F: case Opcodes.L2D:
            case Opcodes.F2I: case Opcodes.F2L: case Opcodes.F2D:
            case Opcodes.D2I: case Opcodes.D2L: case Opcodes.D2F:
            case Opcodes.I2B: case Opcodes.I2C: case Opcodes.I2S:
                return "conv(" + op + ")";
            default: return "op" + op;
        }
    }

    private static boolean isReturnOrThrow(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        return op == Opcodes.RETURN  || op == Opcodes.ARETURN || op == Opcodes.IRETURN
            || op == Opcodes.LRETURN || op == Opcodes.FRETURN || op == Opcodes.DRETURN
            || op == Opcodes.ATHROW;
    }

    /** A {@code tableswitch}/{@code lookupswitch}: a multi-way branch (not a JumpInsnNode). */
    private static boolean isSwitch(AbstractInsnNode insn) {
        return insn instanceof TableSwitchInsnNode || insn instanceof LookupSwitchInsnNode;
    }

    /** All branch targets of a switch node: every case label plus the default. */
    private static List<LabelNode> switchLabels(AbstractInsnNode insn) {
        List<LabelNode> labels = new ArrayList<>();
        if (insn instanceof TableSwitchInsnNode) {
            TableSwitchInsnNode s = (TableSwitchInsnNode) insn;
            labels.addAll(s.labels);
            labels.add(s.dflt);
        } else if (insn instanceof LookupSwitchInsnNode) {
            LookupSwitchInsnNode s = (LookupSwitchInsnNode) insn;
            labels.addAll(s.labels);
            labels.add(s.dflt);
        }
        return labels;
    }

    /**
     * Models JVM class-initialisation triggering (TOPLAS 2010 Ex6/7). The first
     * {@code new C} / {@code getstatic C.x} / {@code putstatic C.x} /
     * {@code invokestatic C.m} runs {@code C.<clinit>}; if that initialiser diverges
     * (Init: {@code int i=0; while(i==0){}}) the triggering method diverges too. This
     * was unmodelled, so {@code Init.n} (a lone {@code putstatic A.f}) was unsoundly
     * proved terminating.
     *
     * <p>Conservatively (the once-semantics and trigger reachability are ignored —
     * sound, only imprecise), prepend a synthetic entry block calling
     * {@code C.<clinit>()} before any method triggering {@code C}, for each distinct
     * triggered {@code C} whose initialiser is loaded. The synthetic call is 0-arg,
     * void and stack-neutral, so it flows through the ordinary divergent-call
     * machinery: a diverging {@code <clinit>} keeps its divergent clause (the caller
     * becomes UNKNOWN); a certified-terminating one is dropped (no effect). Skips a
     * class's own {@code <clinit>} (it cannot trigger itself).
     */
    private static void injectClinitTriggers(Program program) {
        String clinitSig = buildSignature("()V");
        for (Method m : program.getMethods().values()) {
            if (m.getStartBlock() == null) continue;             // abstract / no body
            CFG cfg = m.getCfg();
            java.util.LinkedHashSet<String> owners = new java.util.LinkedHashSet<>();
            for (BasicBlock b : cfg.getBlocks()) {
                for (BytecodeInstruction instr : b.getInstructions()) {
                    String owner = triggeredOwner(instr);
                    if (owner != null) owners.add(owner);
                }
            }
            if (owners.isEmpty()) continue;
            int nextId = 1;
            for (BasicBlock b : cfg.getBlocks()) nextId = Math.max(nextId, b.getId() + 1);
            for (String owner : owners) {
                Method clinit = program.resolve(
                        java.util.Collections.singletonList(owner), "<clinit>", clinitSig);
                // Skip when there is no loaded <clinit>, or when the access is to a
                // static of the method's OWN class: by JVM rule a class is already
                // initialised (or mid-init, for its own <init>/<clinit>/$values chain)
                // before any of its methods run, so a same-class access never triggers
                // a fresh <clinit>. Injecting one anyway creates a spurious
                // <clinit> ↔ $values recursion (an enum's <clinit> calls $values, which
                // reads the enum constants) that makes every enum-touching method
                // UNKNOWN. Guarding on the declaring class (not just clinit == m) cuts
                // that cycle. Sound: clinit runs at most once (JLS §12.4).
                if (clinit == null || owner.equals(m.getDeclaringClass())) continue;
                BasicBlock oldEntry = m.getStartBlock();
                List<BytecodeInstruction> instrs = new ArrayList<>();
                instrs.add(new CallInstruction(owner + ".<clinit>" + clinit.getSignature(), true));
                BasicBlock trigger = new BasicBlock(nextId++, instrs);
                cfg.addEntryBlock(trigger);
                cfg.addEdge(trigger, oldEntry);
            }
        }
    }

    /** The class whose {@code <clinit>} a triggering instruction runs, or {@code null}. */
    private static String triggeredOwner(BytecodeInstruction instr) {
        if (instr instanceof NewInstruction) return ((NewInstruction) instr).getClassName();
        if (instr instanceof GetStaticInstruction) return ((GetStaticInstruction) instr).getOwner();
        if (instr instanceof PutStaticInstruction) return ((PutStaticInstruction) instr).getOwner();
        if (instr instanceof CallInstruction) {
            CallInstruction c = (CallInstruction) instr;
            if (c.isStatic() && !c.getImplementationClasses().isEmpty()) {
                return c.getImplementationClasses().get(0);
            }
        }
        return null;
    }

    /**
     * Whether an instruction may raise an exception caught by a handler — i.e. an
     * instruction the article puts a {@code catch} after (TOPLAS 2010 §5). Over-
     * approximates: a handler reachable only by such an instruction must keep its
     * incoming exceptional edge, otherwise it is pruned as dead code and a retry
     * loop inside it silently disappears (an unsound TERMINATES — structurally the
     * {@code Init.n} bug). A later null-pointer analysis refines this per call site
     * (a provably-non-null receiver cannot throw NPE, so its catch edge is pruned).
     */
    /**
     * Whether an exception thrown by {@code insn} can be caught by a handler whose
     * declared catch type is {@code catchType} (an internal class name, or
     * {@code null} for a {@code finally} / catch-all). Drives the type-aware
     * exceptional-edge pruning (TOPLAS 2010 §5 {@code top_is_instance_of}): an
     * {@code if_icmp}-free {@code getfield} can only raise a {@code
     * NullPointerException}, so a {@code catch (IOException)} over it is unreachable
     * and its edge is spurious. Sound because a JVM built-in exception's ancestor
     * chain is fixed and fully known (all in {@code java.lang}/{@code java.io}, and
     * no user class can be inserted above it), so "this catch type catches it" is
     * decidable exactly. Conservative: instructions with an OPEN exception set
     * ({@code invoke*} — the callee may throw anything; {@code athrow} — the stack
     * top is any type; monitors — fuzzy) return {@code true} (never pruned).
     */
    private static boolean handlerCatches(AbstractInsnNode insn, String catchType) {
        if (catchType == null) return true;                 // finally / catch-all
        Set<String> thrown = thrownExceptionTypes(insn);
        if (thrown == null) return true;                    // open exception set → keep
        return thrown.contains(catchType);                  // closed: caught iff catch type is an ancestor
    }

    /**
     * The ancestor-closed set of JVM exception types {@code insn} can raise (each
     * thrown type plus all its supertypes up to {@code Throwable}), or {@code null}
     * when the set is open (the caller must then never prune). A catch type catches
     * the instruction iff it is a member of this union of ancestor chains.
     */
    private static Set<String> thrownExceptionTypes(AbstractInsnNode insn) {
        switch (insn.getOpcode()) {
            case Opcodes.GETFIELD:
            case Opcodes.PUTFIELD:
            case Opcodes.ARRAYLENGTH:
                return runtimeChain("java/lang/NullPointerException");
            case Opcodes.IDIV: case Opcodes.LDIV:
            case Opcodes.IREM: case Opcodes.LREM:
                return runtimeChain("java/lang/ArithmeticException");
            case Opcodes.CHECKCAST:
                return runtimeChain("java/lang/ClassCastException");
            case Opcodes.NEWARRAY: case Opcodes.ANEWARRAY: case Opcodes.MULTIANEWARRAY:
                return runtimeChain("java/lang/NegativeArraySizeException");
            case Opcodes.IALOAD: case Opcodes.LALOAD: case Opcodes.FALOAD:
            case Opcodes.DALOAD: case Opcodes.AALOAD: case Opcodes.BALOAD:
            case Opcodes.CALOAD: case Opcodes.SALOAD:
                return runtimeChain("java/lang/NullPointerException",
                        "java/lang/ArrayIndexOutOfBoundsException", "java/lang/IndexOutOfBoundsException");
            case Opcodes.IASTORE: case Opcodes.LASTORE: case Opcodes.FASTORE:
            case Opcodes.DASTORE: case Opcodes.BASTORE: case Opcodes.CASTORE: case Opcodes.SASTORE:
                return runtimeChain("java/lang/NullPointerException",
                        "java/lang/ArrayIndexOutOfBoundsException", "java/lang/IndexOutOfBoundsException");
            case Opcodes.AASTORE:   // additionally ArrayStoreException
                return runtimeChain("java/lang/NullPointerException",
                        "java/lang/ArrayIndexOutOfBoundsException", "java/lang/IndexOutOfBoundsException",
                        "java/lang/ArrayStoreException");
            default:
                // invoke* (callee throws anything), athrow (any stack-top type),
                // monitorenter/exit (NPE + IllegalMonitorStateException, fuzzy): OPEN.
                return null;
        }
    }

    /** {@code specifics} plus the shared RuntimeException→Exception→Throwable tail. */
    private static Set<String> runtimeChain(String... specifics) {
        Set<String> s = new java.util.LinkedHashSet<String>();
        for (String c : specifics) s.add(c);
        s.add("java/lang/RuntimeException");
        s.add("java/lang/Exception");
        s.add("java/lang/Throwable");
        return s;
    }

    private static boolean canThrow(AbstractInsnNode insn) {
        switch (insn.getOpcode()) {
            case Opcodes.GETFIELD:
            case Opcodes.PUTFIELD:
            case Opcodes.INVOKEVIRTUAL:
            case Opcodes.INVOKESPECIAL:
            case Opcodes.INVOKESTATIC:
            case Opcodes.INVOKEINTERFACE:
            case Opcodes.ATHROW:
            // Integer/long division and remainder raise ArithmeticException (/ by zero).
            // Float/double division does not (it yields Infinity/NaN).
            case Opcodes.IDIV: case Opcodes.LDIV:
            case Opcodes.IREM: case Opcodes.LREM:
            // checkcast raises ClassCastException.
            case Opcodes.CHECKCAST:
            // monitorenter / monitorexit raise NullPointerException (null lock) /
            // IllegalMonitorStateException.
            case Opcodes.MONITORENTER:
            case Opcodes.MONITOREXIT:
            // Array allocation raises NegativeArraySizeException.
            case Opcodes.NEWARRAY:
            case Opcodes.ANEWARRAY:
            case Opcodes.MULTIANEWARRAY:
            // Array accesses raise NullPointerException / ArrayIndexOutOfBounds.
            case Opcodes.ARRAYLENGTH:
            case Opcodes.IALOAD: case Opcodes.LALOAD: case Opcodes.FALOAD:
            case Opcodes.DALOAD: case Opcodes.AALOAD: case Opcodes.BALOAD:
            case Opcodes.CALOAD: case Opcodes.SALOAD:
            case Opcodes.IASTORE: case Opcodes.LASTORE: case Opcodes.FASTORE:
            case Opcodes.DASTORE: case Opcodes.AASTORE: case Opcodes.BASTORE:
            case Opcodes.CASTORE: case Opcodes.SASTORE:
                return true;
            default:
                return false;
        }
    }

    // -------------------------------------------------------------------------
    // Descriptor / name helpers
    // -------------------------------------------------------------------------

    static String buildSignature(String desc) {
        Type[] args = Type.getArgumentTypes(desc);
        Type ret = Type.getReturnType(desc);
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < args.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(typeToSimple(args[i]));
        }
        return sb.append("):").append(typeToSimple(ret)).toString();
    }

    static String simpleClassName(String internalName) {
        int slash = internalName.lastIndexOf('/');
        return slash >= 0 ? internalName.substring(slash + 1) : internalName;
    }

    private static String typeToSimple(Type t) {
        switch (t.getSort()) {
            case Type.VOID:    return "void";
            case Type.INT:     return "int";
            case Type.LONG:    return "long";
            case Type.FLOAT:   return "float";
            case Type.DOUBLE:  return "double";
            case Type.BOOLEAN: return "boolean";
            case Type.CHAR:    return "char";
            case Type.BYTE:    return "byte";
            case Type.SHORT:   return "short";
            case Type.OBJECT:  return simpleClassName(t.getInternalName());
            case Type.ARRAY:   return typeToSimple(t.getElementType()) + "[]";
            default:           return t.getDescriptor();
        }
    }

    /** Field discriminator used by {@link GetFieldInstruction}: {@code "prim"} or {@code "ref"}. */
    private static String fieldKind(String desc) {
        String simple = typeToSimple(Type.getType(desc));
        switch (simple) {
            case "int": case "long": case "float": case "double":
            case "boolean": case "char": case "byte": case "short":
                return "prim";
            default:
                return simple;
        }
    }

    private static String parseReturnType(String simpleSignature) {
        int colon = simpleSignature.lastIndexOf(':');
        return colon < 0 ? "void" : simpleSignature.substring(colon + 1);
    }
}
