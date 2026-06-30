package fr.univreunion.bcterm.program;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A whole program: a set of methods identified by their qualified name
 * ({@code Class.method(signature)}).
 *
 * <p>The legacy operational {@code execute} entry-points are gone — see
 * {@link Method} for the rationale. Analyses are kicked off from the
 * {@link fr.univreunion.bcterm.denotational.InterpretationFixpoint} of each
 * analysis, parameterised by this {@code Program} as their source of method
 * bodies.
 */
public final class Program {

    private final String name;
    /** Methods keyed by their immutable identity {@link Method#qualifiedName()}. */
    private final Map<String, Method> methods = new LinkedHashMap<>();
    /** How many loaded methods share each bare name — drives {@link #presentationName}. */
    private final Map<String, Integer> bareNameCounts = new LinkedHashMap<>();
    /** Direct supertypes (superclass + interfaces, simple names) of each loaded class. */
    private final Map<String, List<String>> supertypes = new LinkedHashMap<>();
    /** Loaded class → declared REFERENCE field descriptors (type-reachability oracle). */
    private final Map<String, List<String>> classRefFieldDescs = new LinkedHashMap<>();
    /** Loaded classes that are interfaces (their implementors are open-ended: proxies, lambdas). */
    private final Set<String> interfaceClasses = new java.util.LinkedHashSet<>();
    /**
     * Closure bodies per functional-interface method (audit 1b). Key is the SAM
     * identity {@code interfaceInternal + "." + name + signature}; value is the set
     * of {@code lambda$X$N} / method-reference implementation methods built (by some
     * {@code invokedynamic} in the program) for that SAM. Used as the sound CHA
     * over-approximation for a functional-interface call whose receiver closure
     * could not be pinned to a single body by the intra-procedural points-to.
     */
    private final Map<String, java.util.LinkedHashSet<String>> lambdaImpls = new LinkedHashMap<>();
    private String mainMethodName;

    /**
     * Memoisation of call resolution. {@link #resolve}, {@link #concreteImplementations},
     * {@link #lambdaImplementationsFor} and {@link #isSubtype} are pure functions of the
     * (post-load, frozen) {@link #methods}/{@link #supertypes}/{@link #lambdaImpls} maps,
     * yet the polyhedral summary fixpoint re-invokes them for every call site on every
     * block pass — each doing an O(methods) linear scan with subtype walks. These caches
     * turn that into a hash lookup. They are <em>structural</em> (no analysis state), use
     * a HashMap so {@code null} is a valid cached "external/unresolved" answer, and are
     * cleared whenever the program shape changes ({@link #clearResolutionCaches}), so they
     * can never serve a stale answer. This is JVM-heap only — orthogonal to the Apron
     * native-memory bound (it does not retain polyhedra).
     *
     * <p>Thread-safety: the whole-program ITS export (T2) runs the per-method polyhedral
     * builder across a thread pool, and every worker resolves call targets through these
     * memos. They are wrapped in {@link java.util.Collections#synchronizedMap} — a plain
     * {@code HashMap} (so {@code null} stays a valid "external/unresolved" cached answer,
     * unlike {@code ConcurrentHashMap}) with each operation serialised. The
     * get-miss-compute-put sequence is not atomic, but every cached function is a
     * <em>pure</em> structural query, so a race that lets two workers both compute and put
     * the same key yields the identical value: the export stays byte-identical. No cache is
     * ever cleared during an export (the only mutation, {@link Method#markUnsupported}, sets
     * a method flag the resolution scans do not consult), so a concurrent reader never
     * observes a half-rebuilt cache.
     */
    private final Map<String, Method> resolveCache =
            java.util.Collections.synchronizedMap(new java.util.HashMap<>());
    private final Map<String, List<Method>> concreteImplCache =
            java.util.Collections.synchronizedMap(new java.util.HashMap<>());
    private final Map<String, List<Method>> lambdaImplCache =
            java.util.Collections.synchronizedMap(new java.util.HashMap<>());
    private final Map<String, Boolean> subtypeCache =
            java.util.Collections.synchronizedMap(new java.util.HashMap<>());

    /**
     * Index of methods by {@code getName()+getSignature()} (the glued key the
     * resolution scans compare against). Both {@link #resolveInherited} and
     * {@link #concreteImplementations} otherwise rescan every loaded method on each
     * cache miss — O(methods) per distinct call shape, the whole-jar export's top
     * cost once the sharing analysis was indexed. Bucketing collapses that to the
     * handful of same-name/signature methods. Built lazily, preserves
     * {@link #methods} insertion order (so candidate order — hence the
     * ambiguity/impl-list results — is byte-identical to the scan), and cleared with
     * the resolution caches on any program-shape change.
     *
     * <p>{@code volatile} + double-checked locking in {@link #methodsByNameSig()}: a T2
     * export worker reads the index through {@link #concreteImplementations}, so it is
     * built once under {@code this} and published safely; the volatile read after warm-up
     * is contention-free.
     */
    private volatile Map<String, List<Method>> methodsByNameSig;

    public Program(String name) {
        this.name = name;
    }

    /** Drops all memoised resolution answers; called on any change to the program shape. */
    private void clearResolutionCaches() {
        resolveCache.clear();
        concreteImplCache.clear();
        lambdaImplCache.clear();
        subtypeCache.clear();
        methodsByNameSig = null;
    }

    /** Lazily-built, insertion-ordered index of methods by glued {@code name+signature}. */
    private Map<String, List<Method>> methodsByNameSig() {
        Map<String, List<Method>> idx = methodsByNameSig;
        if (idx == null) {
            synchronized (this) {
                idx = methodsByNameSig;
                if (idx == null) {
                    idx = new java.util.HashMap<>();
                    for (Method m : methods.values())
                        idx.computeIfAbsent(m.getName() + m.getSignature(),
                                k -> new ArrayList<>()).add(m);
                    methodsByNameSig = idx;
                }
            }
        }
        return idx;
    }

    public String getName() {
        return name;
    }

    /**
     * View of the methods keyed by their <em>presentation</em> name (bare when
     * unique, qualified on collision) — preserving insertion order. Identity is
     * stored qualified internally; this rendering is what callers and the
     * single-class tests expect (e.g. {@code containsKey("size")}).
     */
    public Map<String, Method> getMethods() {
        Map<String, Method> view = new LinkedHashMap<>();
        for (Method m : methods.values()) view.put(presentationName(m), m);
        return view;
    }

    public Set<String> getMethodNames() {
        return getMethods().keySet();
    }

    /**
     * Presentation name of a method: its bare {@link Method#getName()} when that
     * name is unique among loaded methods, otherwise its {@link Method#qualifiedName()}.
     * Pure function of the current method set; no per-method mutable state.
     */
    public String presentationName(Method m) {
        Integer c = bareNameCounts.get(m.getName());
        return (c != null && c == 1) ? m.getName() : m.qualifiedName();
    }

    /**
     * Looks up a method by its whole-program key. The key is the
     * {@link Method#qualifiedName()} ({@code Class.name(sig)}). For backward
     * compatibility with callers that only know a bare {@code name(sig)} (no
     * class), a unique match on the bare suffix is also accepted.
     */
    public Method getMethod(String methodKey) {
        Method m = methods.get(methodKey);
        if (m == null) m = resolveBare(methodKey);
        if (m == null) {
            throw new IllegalArgumentException("Method " + methodKey + " does not exist in program " + name);
        }
        return m;
    }

    /** As {@link #getMethod} but returns {@code null} instead of throwing. */
    public Method findMethod(String methodKey) {
        Method m = methods.get(methodKey);
        return m != null ? m : resolveBare(methodKey);
    }

    /**
     * Class-aware call resolution: among the receiver classes {@code implClasses}
     * of a virtual call, return the first that declares {@code name+signature}.
     * Falls back to a unique bare {@code name+signature} match when no class
     * qualifies (e.g. a call whose owner was not loaded). Returns {@code null}
     * when unresolved (an external/library method).
     */
    public Method resolve(List<String> implClasses, String name, String signature) {
        String sig = signature == null ? "" : signature;
        StringBuilder key = new StringBuilder();
        if (implClasses != null) for (String c : implClasses) key.append(c).append('');
        key.append('').append(name).append('').append(sig);
        String k = key.toString();
        if (resolveCache.containsKey(k)) return resolveCache.get(k);
        Method r = resolveUncached(implClasses, name, sig);
        resolveCache.put(k, r);
        return r;
    }

    private Method resolveUncached(List<String> implClasses, String name, String sig) {
        if (implClasses != null) {
            for (String cls : implClasses) {
                Method m = methods.get(cls + "." + name + sig);
                if (m != null) return m;
            }
        }
        // A constructor is class-specific: invokespecial names an EXACT owner and
        // <init> is never inherited, so it can only resolve by the exact-owner match
        // above. The bare cross-class fallback must NOT apply to it — otherwise an
        // unloaded super() call (e.g. an enum's super Enum.<init>(String,int)) would
        // resolve to a same-signature <init> in the current loaded class, fabricating
        // a self-recursion (the spurious enum <init>/<clinit> cycle that left every
        // enum-touching method UNKNOWN).
        if ("<init>".equals(name)) return null;
        return resolveInherited(implClasses, name + sig);
    }

    /**
     * Inherited-method resolution: the exact owner declares no own body, so the
     * call targets a definition inherited from a supertype. Return the unique
     * loaded method with this {@code name+signature} whose declaring class is a
     * genuine ancestor of one of the {@code implClasses} (the receiver's static
     * type), per {@link #isSubtype}; {@code null} when absent or ambiguous.
     *
     * <p>The subtype restriction is the soundness fix for the bare cross-class
     * fallback that preceded it: matching by {@code name+signature} ALONE grabbed
     * a coincidentally same-signature method of an UNRELATED class when the real
     * owner is external/unloaded (e.g. {@code invokevirtual StringBuilder.toString()}
     * resolved to {@code Entry.toString}, fabricating a self-recursive ITS cycle
     * that left a straight-line method UNKNOWN). A library callee has no loaded
     * ancestor here, so it correctly falls through to the open-world external token.
     */
    private Method resolveInherited(List<String> implClasses, String bareKey) {
        if (implClasses == null || implClasses.isEmpty()) return null;
        Method unique = null;
        for (Method m : methodsByNameSig().getOrDefault(bareKey, java.util.Collections.<Method>emptyList())) {
            boolean inherited = false;
            for (String owner : implClasses) {
                if (isSubtype(owner, m.getDeclaringClass())) { inherited = true; break; }
            }
            if (!inherited) continue;
            if (unique != null && unique != m) return null;   // ambiguous across the hierarchy
            unique = m;
        }
        return unique;
    }

    /**
     * Unique match on a bare key, which may be {@code name(sig)} or just
     * {@code name}; {@code null} when absent or ambiguous across classes. Used
     * only by the backward-compatible {@link #getMethod}/{@link #findMethod}
     * key lookups (a caller that knows just a bare method key, not the class) —
     * NOT by call resolution, which uses the subtype-restricted
     * {@link #resolveInherited} to avoid cross-class signature collisions.
     */
    private Method resolveBare(String bareKey) {
        Method hit = methods.get(bareKey);
        if (hit != null) return hit;
        Method unique = null;
        for (Method m : methods.values()) {
            if ((m.getName() + m.getSignature()).equals(bareKey) || m.getName().equals(bareKey)) {
                if (unique != null) return null;   // ambiguous across classes
                unique = m;
            }
        }
        return unique;
    }

    /** Shared identifier sanitiser for CLP/ITS predicate names. */
    public static String sanitize(String s) {
        return s == null ? "" : s.replaceAll("[^A-Za-z0-9_]", "_");
    }

    public String getMainMethodName() {
        return mainMethodName;
    }

    public void setMainMethodName(String methodName) {
        if (findMethod(methodName) == null) {
            throw new IllegalArgumentException("Method " + methodName + " does not exist in program " + name);
        }
        this.mainMethodName = methodName;
    }

    /**
     * Adds a method under its immutable qualified identity. Same-named methods of
     * different classes coexist without collision; bare-name presentation is then
     * resolved per {@link #presentationName}.
     *
     * <p><b>Package-collision fail-safe (audit S3).</b> Our identity is the
     * <em>simple</em> declaring class name + name + signature (the importer drops
     * the package via {@code simpleClassName}). Two top-level classes with the
     * same simple name in different packages ({@code a/Foo} and {@code b/Foo})
     * therefore collapse to one key, and the second add would silently overwrite
     * the first — so a call to {@code Foo.m} could resolve to the wrong body, an
     * unsoundness (false YES if the evicted body diverges while the survivor
     * terminates). A re-add of an existing key can only be this collision:
     * overloads differ by signature (distinct keys) and no method is imported
     * twice. Degrade safely — mark BOTH the incumbent and the newcomer
     * unsupported so the verdict is UNKNOWN, never a wrong YES. The proper fix is
     * end-to-end qualified identity (carry the package through CHA / resolve /
     * clinit / functor naming), tracked as a deep chantier.
     */
    public void addMethod(Method method) {
        method.setProgram(this);
        String key = method.qualifiedName();
        Method incumbent = methods.get(key);
        if (incumbent != null && incumbent != method) {
            String reason = "ambiguous identity: another class shares simple name '"
                    + method.getDeclaringClass() + "' (package collision; key " + key + ")";
            incumbent.markUnsupported(reason);
            method.markUnsupported(reason);
        }
        methods.put(key, method);
        bareNameCounts.merge(method.getName(), 1, Integer::sum);
        if (mainMethodName == null) {
            mainMethodName = method.qualifiedName();
        }
        clearResolutionCaches();
    }

    /** Records a loaded class's direct supertypes (its superclass and interfaces). */
    public void addSupertypes(String cls, List<String> directSupertypes) {
        supertypes.put(cls, new ArrayList<>(directSupertypes));
        clearResolutionCaches();
    }

    /**
     * Records a loaded class's heap shape for the type-reachability oracle
     * ({@code TypeReachability}): whether it is an interface and the descriptors
     * of its declared REFERENCE fields ({@code Lpkg/Cls;} / array descriptors —
     * primitive fields carry no reachability and are not recorded).
     */
    public void registerClassShape(String cls, boolean isInterface, List<String> refFieldDescs) {
        classRefFieldDescs.put(cls, new ArrayList<>(refFieldDescs));
        if (isInterface) interfaceClasses.add(cls);
        clearResolutionCaches();
    }

    /** Internal names of every loaded class whose shape was registered. */
    public Set<String> loadedClassNames() {
        return java.util.Collections.unmodifiableSet(classRefFieldDescs.keySet());
    }

    /** Declared reference-field descriptors of {@code cls}, or {@code null} if not loaded. */
    public List<String> refFieldDescsOf(String cls) {
        List<String> f = classRefFieldDescs.get(cls);
        return f == null ? null : java.util.Collections.unmodifiableList(f);
    }

    /** Whether loaded class {@code cls} is an interface. */
    public boolean isInterfaceClass(String cls) {
        return interfaceClasses.contains(cls);
    }

    /** Direct supertypes of a loaded class, or {@code null} if not loaded. */
    public List<String> directSupertypesOf(String cls) {
        List<String> s = supertypes.get(cls);
        return s == null ? null : java.util.Collections.unmodifiableList(s);
    }

    /**
     * Whether every possible runtime target of a call with these implementation
     * classes is a LOADED method: either the call resolves exactly, or its static
     * type is a loaded non-interface class — under the pipeline's closed-world CHA
     * (loaded classes only have loaded subtypes; cf. {@link #concreteImplementations})
     * every override then lives in a loaded class. An INTERFACE static type stays
     * open (dynamic proxies, unloaded closures), as does an external one. This is
     * the guard under which a bare-name-merged effect summary (a sound union over
     * the loaded homonyms) covers the call's actual targets (audit S2).
     */
    public boolean dispatchClosedOverLoaded(List<String> implClasses, String name, String signature) {
        if (resolve(implClasses, name, signature) != null) return true;
        if (implClasses == null) return false;
        for (String impl : implClasses) {
            if (classRefFieldDescs.containsKey(impl) && !interfaceClasses.contains(impl)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Records that some {@code invokedynamic} builds a closure implementing the SAM
     * {@code interfaceInternal.name+signature} with body {@code implMethodKey} (a
     * {@code cls.name+sig} method key). Feeds {@link #lambdaImplementationsFor}.
     */
    public void registerLambdaImpl(String interfaceInternal, String name, String signature,
                                   String implMethodKey) {
        lambdaImpls.computeIfAbsent(interfaceInternal + "." + name + signature,
                k -> new java.util.LinkedHashSet<>()).add(implMethodKey);
        clearResolutionCaches();
    }

    /**
     * Every loaded closure body that could satisfy a functional-interface call to
     * {@code staticType.name+signature} — i.e. registered for that SAM on any loaded
     * subtype of {@code staticType}. The sound CHA over-approximation for a call
     * whose receiver closure was not pinned to a single body (escaped lambda).
     */
    public List<Method> lambdaImplementationsFor(String staticType, String name, String signature) {
        String sig = signature == null ? "" : signature;
        String k = staticType + "" + name + "" + sig;
        List<Method> cached = lambdaImplCache.get(k);
        if (cached != null) return cached;
        List<Method> impls = new ArrayList<>();
        for (Map.Entry<String, java.util.LinkedHashSet<String>> e : lambdaImpls.entrySet()) {
            int dot = e.getKey().indexOf('.');
            String itf = e.getKey().substring(0, dot);
            String samNameSig = e.getKey().substring(dot + 1);
            if (!samNameSig.equals(name + sig)) continue;
            if (!isSubtype(itf, staticType)) continue;
            for (String key : e.getValue()) {
                Method m = methods.get(key);
                if (m != null && m.getStartBlock() != null) impls.add(m);
            }
        }
        lambdaImplCache.put(k, impls);
        return impls;
    }

    /** True iff {@code sub} equals {@code sup} or transitively extends/implements it. */
    public boolean isSubtype(String sub, String sup) {
        if (sub == null || sup == null) return false;
        String sk = sub + "\u0001" + sup;
        Boolean hit = subtypeCache.get(sk);
        if (hit != null) return hit;
        boolean r = isSubtypeUncached(sub, sup);
        subtypeCache.put(sk, r);
        return r;
    }

    private boolean isSubtypeUncached(String sub, String sup) {
        Deque<String> work = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        work.push(sub);
        while (!work.isEmpty()) {
            String c = work.pop();
            if (c.equals(sup)) return true;
            if (!seen.add(c)) continue;
            List<String> sups = supertypes.get(c);
            if (sups != null) {
                for (String s : sups) work.push(s);
            }
        }
        return false;
    }

    /**
     * Class Hierarchy Analysis for a virtual call: every CONCRETE (with-body)
     * implementation of {@code name+signature} that runtime dispatch could reach
     * when the receiver's static type is {@code staticType} — i.e. methods declared
     * by a loaded subtype of {@code staticType}. Returned in loaded order; empty
     * when the static type is unknown or has no loaded concrete implementation
     * (the caller then falls back to single-target resolution).
     */
    public List<Method> concreteImplementations(String staticType, String name, String signature) {
        String sig = signature == null ? "" : signature;
        String k = staticType + "" + name + "" + sig;
        List<Method> cached = concreteImplCache.get(k);
        if (cached != null) return cached;
        List<Method> impls = new ArrayList<>();
        for (Method m : methodsByNameSig().getOrDefault(name + sig, java.util.Collections.<Method>emptyList())) {
            if (!m.getName().equals(name) || !m.getSignature().equals(sig)) continue;  // drop glued-key collisions
            if (m.getStartBlock() == null) continue;           // abstract / no body
            if (isSubtype(m.getDeclaringClass(), staticType)) impls.add(m);
        }
        concreteImplCache.put(k, impls);
        return impls;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("Program: ").append(name).append('\n');
        for (Method m : methods.values()) {
            sb.append("  ").append(m).append('\n');
        }
        return sb.toString();
    }
}
