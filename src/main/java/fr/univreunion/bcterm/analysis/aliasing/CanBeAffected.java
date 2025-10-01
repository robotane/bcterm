package fr.univreunion.bcterm.analysis.aliasing;

import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Predicate {@code canBeAffected(E, ins)} — whether expression {@code E}
 * might change its value when instruction {@code ins} executes.
 *
 * <p>Def 8 of Nikolić &amp; Spoto ICTAC 2012, p.79.  {@code canBeAffected}
 * takes τ (before ins) and τ' (after ins) as context.
 *
 * <p>The table in Def 8 (per expression kind):
 * <ul>
 *   <li>{@code n ∈ V}: always {@code false}.</li>
 *   <li>{@code v ∈ dom(τ)}: {@code (v ∉ dom(τ')) ∨ (ins = inc k x ∧ v = l_k)
 *       ∨ (ins = getfield f ∧ v = s_{j-1}) ∨ (ins = store k t ∧ v = l_k)
 *       ∨ (ins = op ∧ v = s_{j-2})}.</li>
 *   <li>{@code E₁ ⊕ E₂}: {@code canBeAffected(E₁,ins) ∨ canBeAffected(E₂,ins)}.</li>
 *   <li>{@code E.g}: {@code canBeAffected(E,ins) ∨ (ins = putfield f ∧ f = g)
 *       ∨ (ins = call m ∧ m might modify g)}.</li>
 *   <li>{@code E₀.m(E₁,…,Eₙ)}: {@code ∨ᵢ canBeAffected(Eᵢ,ins)
 *       ∨ (ins = putfield f ∧ f ∈ flds(E))
 *       ∨ (ins = call m ∧ m might modify a field in flds(E))}.</li>
 * </ul>
 */
public final class CanBeAffected {

    private CanBeAffected() {}

    /**
     * Returns {@code true} if {@code E} might change its value when
     * {@code ins} executes.
     *
     * @param e                        expression to test
     * @param tau                      type environment BEFORE ins (Def 8: τ)
     * @param tauPrime                 type environment AFTER ins (Def 8: τ')
     * @param ins                      the bytecode instruction
     * @param methodsMightWriteFields  map method-name → fields it might write;
     *                                 {@code null} = conservative (all fields)
     */
    public static boolean canBeAffected(AliasExpression e,
                                         TypeEnvironment tau,
                                         TypeEnvironment tauPrime,
                                         BytecodeInstruction ins,
                                         Map<String, Set<String>> methodsMightWriteFields) {
        if (e instanceof AliasExpression.IntLiteral) return false;

        if (e instanceof AliasExpression.Var) {
            String v = ((AliasExpression.Var) e).getName();
            // v ∉ dom(τ')
            if (tauPrime.typeOf(v) == null) return true;
            // inc k x ∧ v = l_k  — handled by IncArc (no IncInstruction in bytecode subset)
            // store k t ∧ v = l_k
            if (ins instanceof StoreInstruction) {
                int k = ((StoreInstruction) ins).getIndex();
                return v.equals("l" + k);
            }
            // getfield f ∧ v = s_{j-1}  (receiver slot changes meaning)
            if (ins instanceof GetFieldInstruction) {
                int j = tau.stack();
                return v.equals("s" + (j - 1));
            }
            // op ∧ v = s_{j-2}
            if (isOpInstruction(ins)) {
                int j = tau.stack();
                return j >= 2 && v.equals("s" + (j - 2));
            }
            // ifne/ifeq pop the top: v = s_{j-1} disappears (covered by v ∉ dom(τ'))
            return false;
        }

        if (e instanceof AliasExpression.BinOp) {
            AliasExpression.BinOp b = (AliasExpression.BinOp) e;
            return canBeAffected(b.getLeft(), tau, tauPrime, ins, methodsMightWriteFields)
                || canBeAffected(b.getRight(), tau, tauPrime, ins, methodsMightWriteFields);
        }

        if (e instanceof AliasExpression.FieldAccess) {
            AliasExpression.FieldAccess fa = (AliasExpression.FieldAccess) e;
            if (canBeAffected(fa.getReceiver(), tau, tauPrime, ins, methodsMightWriteFields)) return true;
            // putfield f ∧ f = g
            if (ins instanceof PutFieldInstruction) {
                return ((PutFieldInstruction) ins).getFieldName().equals(fa.getField());
            }
            // call m ∧ m might modify g
            if (ins instanceof CallInstruction) {
                return callMightModifyField(
                        (CallInstruction) ins, fa.getField(), methodsMightWriteFields);
            }
            return false;
        }

        if (e instanceof AliasExpression.MethodCall) {
            AliasExpression.MethodCall mc = (AliasExpression.MethodCall) e;
            if (canBeAffected(mc.getReceiver(), tau, tauPrime, ins, methodsMightWriteFields)) return true;
            for (AliasExpression arg : mc.getArgs()) {
                if (canBeAffected(arg, tau, tauPrime, ins, methodsMightWriteFields)) return true;
            }
            Set<String> fields = mc.flds();
            // putfield f ∧ f ∈ flds(E)
            if (ins instanceof PutFieldInstruction) {
                return fields.contains(((PutFieldInstruction) ins).getFieldName());
            }
            // call m ∧ m might modify a field in flds(E)
            if (ins instanceof CallInstruction) {
                for (String f : fields) {
                    if (callMightModifyField((CallInstruction) ins, f, methodsMightWriteFields)) return true;
                }
            }
            return false;
        }

        return true; // conservative
    }

    private static boolean isOpInstruction(BytecodeInstruction ins) {
        return ins instanceof fr.univreunion.bcterm.bytecode.AddInstruction
                || ins instanceof fr.univreunion.bcterm.bytecode.SubInstruction
                || ins instanceof fr.univreunion.bcterm.bytecode.MulInstruction
                || ins instanceof fr.univreunion.bcterm.bytecode.DivInstruction
                || ins instanceof fr.univreunion.bcterm.bytecode.ShlInstruction
                || ins instanceof fr.univreunion.bcterm.bytecode.ShrInstruction
                || ins instanceof fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
    }

    private static boolean callMightModifyField(CallInstruction call,
                                                 String field,
                                                 Map<String, Set<String>> methodsMightWriteFields) {
        if (methodsMightWriteFields == null) return true;
        for (String klass : call.getImplementationClasses()) {
            String key = klass + "." + call.getMethodName() + call.getSignature();
            Set<String> written = methodsMightWriteFields.get(key);
            if (written == null) return true; // unknown: conservative
            if (written.contains(field)) return true;
        }
        return false;
    }
}
