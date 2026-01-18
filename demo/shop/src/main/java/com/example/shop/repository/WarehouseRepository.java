package com.example.shop.repository;

import com.example.shop.model.Warehouse;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Repository;

/** In-memory warehouse storage. */
@Repository
public class WarehouseRepository {
    private final List<Warehouse> warehouses = new ArrayList<>();

    public List<Warehouse> findAll() {
        return warehouses;
    }

    public void save(Warehouse w) {
        warehouses.add(w);
    }
}
