package com.example.shop.repository;

import com.example.shop.model.LineItem;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Repository;

/** In-memory order line storage. */
@Repository
public class OrderRepository {
    private final List<LineItem> lines = new ArrayList<>();

    public List<LineItem> findAll() {
        return lines;
    }

    public void save(LineItem line) {
        lines.add(line);
    }
}
