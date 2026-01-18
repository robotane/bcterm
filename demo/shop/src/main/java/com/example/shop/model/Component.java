package com.example.shop.model;

import java.util.ArrayList;
import java.util.List;
import lombok.Getter;

/** A bill-of-materials node: a part made of sub-parts. A well-formed BOM is a DAG. */
@Getter
public class Component {
    private final String partNumber;
    private final List<Component> parts = new ArrayList<>();

    public Component(String partNumber) {
        this.partNumber = partNumber;
    }

    public void addPart(Component c) {
        parts.add(c);
    }
}
