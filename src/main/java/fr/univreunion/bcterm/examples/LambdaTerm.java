package fr.univreunion.bcterm.examples;

import java.util.function.IntUnaryOperator;

/**
 * {@code invokedynamic} coverage fixture (lambda, method reference, string
 * concatenation). These compile to {@code invokedynamic} bootstrapped by
 * {@code LambdaMetafactory} / {@code StringConcatFactory}; the opcode used to flag
 * a method UNSUPPORTED. It is now modelled as a synthetic terminating call that
 * pops the captured operands and pushes the closure/string result.
 */
public final class LambdaTerm {

    /** Lambda creation ({@code invokedynamic}) outside a bounded counter loop. */
    int sumLoop(int n) {
        IntUnaryOperator inc = x -> x + 1;     // invokedynamic: LambdaMetafactory
        int r = 0;
        for (int i = 0; i < n; i++) {
            r = inc.applyAsInt(r);
        }
        return r;
    }

    /** String concatenation: {@code invokedynamic} bootstrapped by StringConcatFactory. */
    String greet(String name, int times) {
        return "hi " + name + " x" + times;    // invokedynamic: makeConcatWithConstants
    }
}
