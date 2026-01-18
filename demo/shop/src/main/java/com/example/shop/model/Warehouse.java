package com.example.shop.model;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** A stock location with a number of available units. */
@Getter
@AllArgsConstructor
public class Warehouse {
    private final String code;
    private final int available;
}
