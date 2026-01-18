package com.example.shop.endpoint.rest.controller;

import com.example.shop.model.Component;
import com.example.shop.model.Shipment;
import com.example.shop.service.FulfillmentService;
import java.util.ArrayDeque;
import java.util.Deque;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/fulfilment")
@RequiredArgsConstructor
public class FulfillmentController {

    private final FulfillmentService fulfilment;

    @GetMapping("/explode")
    public int explode(@RequestParam String rootPart) {
        Deque<Component> work = new ArrayDeque<>();
        work.add(new Component(rootPart));
        return fulfilment.explodeBillOfMaterials(work);
    }

    @GetMapping("/poll")
    public int poll(@RequestParam int maxChecks) {
        Shipment pendingForever = new Shipment() {
            @Override public boolean isShipped() { return false; }
            @Override public boolean isPending() { return true; }
        };
        return fulfilment.pollUntilShipped(pendingForever, maxChecks);
    }
}
