package com.example.shop.service;

import com.example.shop.model.LineItem;
import com.example.shop.model.Promotion;
import com.example.shop.repository.OrderRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Pricing, promotions and financing. */
@Service
@RequiredArgsConstructor
public class PricingService {

    private final OrderRepository orders;

    /** [CLEAN] Order subtotal: sum of unit price × quantity over the cart. */
    public int subtotalCents() {
        int total = 0;
        for (LineItem line : orders.findAll()) {
            total += line.getUnitPriceCents() * line.getQuantity();
        }
        return total;
    }

    /**
     * [BUG] Keep applying every promotion in turn until the price drops under the
     * budget. If the remaining promotions all have a minimum-spend threshold that
     * the current (already low) price no longer meets, each returns 0 and the price
     * never moves — the loop never exits. Real "stack discounts until it fits"
     * mistake: there is no guard for "no promotion made progress this pass".
     */
    public int applyPromotionsUntilBudget(int priceCents, int budgetCents, List<Promotion> promotions) {
        while (priceCents > budgetCents) {
            for (Promotion p : promotions) {
                priceCents -= p.discountFor(priceCents);
            }
        }
        return priceCents;
    }

    /**
     * [BUG] Number of monthly instalments to clear a balance. If the configured
     * monthly payment is 0 (or negative, e.g. a credit/refund row mis-mapped), the
     * balance never reaches 0. Real financing bug: the payment comes from config and
     * is not validated as strictly positive.
     */
    public int instalmentCount(int balanceCents, int monthlyCents) {
        int months = 0;
        while (balanceCents > 0) {
            balanceCents -= monthlyCents;
            months++;
        }
        return months;
    }
}
