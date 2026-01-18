package com.example.shop.model;

import lombok.Getter;
import lombok.Setter;

/** A catalogue category with a parent link. The parent chain SHOULD be acyclic. */
@Getter
public class Category {
    private final String name;
    @Setter private Category parent;

    public Category(String name) {
        this.name = name;
    }
}
