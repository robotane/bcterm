package com.example.shop.endpoint.rest.controller;

import com.example.shop.repository.WarehouseRepository;
import com.example.shop.service.InventoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/inventory")
@RequiredArgsConstructor
public class InventoryController {

    private final InventoryService inventory;
    private final WarehouseRepository warehouses;

    @GetMapping("/available")
    public int available() {
        return inventory.totalAvailable();
    }

    @GetMapping("/allocate")
    public int allocate(@RequestParam int demand) {
        return inventory.allocate(demand, warehouses.findAll());
    }
}
