package com.example.shop.model;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** A line on an order: a unit price and a quantity. */
@Getter
@AllArgsConstructor
public class LineItem {
    private final String sku;
    private final int unitPriceCents;
    private final int quantity;
}
