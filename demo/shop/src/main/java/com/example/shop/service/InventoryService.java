package com.example.shop.service;

import com.example.shop.model.Warehouse;
import com.example.shop.repository.WarehouseRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Stock visibility and allocation. */
@Service
@RequiredArgsConstructor
public class InventoryService {

    private final WarehouseRepository warehouses;

    /** [CLEAN] Total units on hand across all warehouses. */
    public int totalAvailable() {
        int sum = 0;
        for (Warehouse w : warehouses.findAll()) {
            sum += w.getAvailable();
        }
        return sum;
    }

    /**
     * [BUG] Allocate a demand across warehouses, draining each in turn until the
     * demand is met. When the total stock is LESS than the demand, every warehouse
     * reports 0 available on the second pass, so {@code take} is 0 and {@code
     * remaining} never reaches 0 — the allocator spins forever. Real bug: the
     * insufficient-stock case is not handled (no "no progress this pass" break).
     */
    public int allocate(int demand, List<Warehouse> sites) {
        int remaining = demand;
        while (remaining > 0) {
            for (Warehouse w : sites) {
                int take = Math.min(remaining, w.getAvailable());
                remaining -= take;
            }
        }
        return demand - remaining;
    }
}
