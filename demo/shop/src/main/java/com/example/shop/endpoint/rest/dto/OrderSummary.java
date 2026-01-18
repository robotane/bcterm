package com.example.shop.endpoint.rest.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** REST view of an order: its total and how many lines it has. */
@Getter
@AllArgsConstructor
public class OrderSummary {
    private final int totalCents;
    private final int lineCount;
}
