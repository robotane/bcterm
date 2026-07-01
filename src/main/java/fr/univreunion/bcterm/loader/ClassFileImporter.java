package fr.univreunion.bcterm.loader;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.ParameterNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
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
 * <h2>Supported JVM opcodes</h2>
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
 * (reported UNKNOWN, body skipped) — see {@link CfgBuilder}. The authoritative,
 * always-current list is the {@link OpcodeTranslator} {@code translate} switch.
 *
 * <h2>Conditional branches</h2>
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
        // Heap shape for the type-reachability oracle: the declared REFERENCE
        // fields (primitive fields carry no reachability) and interface-ness.
        List<String> refFields = new ArrayList<>();
        if (cn.fields != null) {
            for (FieldNode f : cn.fields) {
                if (f.desc != null && (f.desc.startsWith("L") || f.desc.startsWith("["))) {
                    refFields.add(f.desc);
                }
            }
        }
        program.registerClassShape(declaringClass,
                (cn.access & Opcodes.ACC_INTERFACE) != 0, refFields);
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
            CFG cfg = CfgBuilder.buildCFG(mn, unsupportedOps, ownerInternal, lambdaLinks);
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
    // Lambda registration & class-initialisation triggers
    // (the CFG construction itself lives in CfgBuilder / OpcodeTranslator)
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
                //
                // The same rule must hold for the RESOLVED initialiser, not just the
                // syntactic owner: <clinit> is never declared inherited, but resolve()
                // walks the ancestor chain, so `new Leaf()` INSIDE Table.<clinit>
                // (owner Leaf, no Leaf.<clinit>) resolves back to Table.<clinit>
                // itself — a fabricated self-trigger whose ITS shape is an unguarded
                // havoc self-loop that drops every Table-static-touching method to
                // UNKNOWN (Kitten's tables.Table singleton: NonEmptyTable.put and the
                // straight-line NonEmptyTable.<init>). Initialising the subclass does
                // run the superclass initialiser first (JLS §12.4.2) — but from inside
                // that very initialiser (or any same-class method) it is already in
                // progress, i.e. the same re-entrancy no-op as the syntactic case.
                if (clinit == null || owner.equals(m.getDeclaringClass())
                        || clinit.getDeclaringClass().equals(m.getDeclaringClass())) continue;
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

    static String typeToSimple(Type t) {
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

    private static String parseReturnType(String simpleSignature) {
        int colon = simpleSignature.lastIndexOf(':');
        return colon < 0 ? "void" : simpleSignature.substring(colon + 1);
    }
}
