package com.example.shop.model;

/**
 * A promotion rule: how many cents it knocks off a given price. A rule with a
 * minimum-spend threshold returns 0 below the threshold — which is what makes the
 * "apply promotions until under budget" loop able to get stuck.
 */
public interface Promotion {
    int discountFor(int priceCents);
}
