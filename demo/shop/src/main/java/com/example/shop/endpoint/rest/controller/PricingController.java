package com.example.shop.endpoint.rest.controller;

import com.example.shop.endpoint.rest.dto.OrderMapper;
import com.example.shop.endpoint.rest.dto.OrderSummary;
import com.example.shop.repository.OrderRepository;
import com.example.shop.service.PricingService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/pricing")
@RequiredArgsConstructor
public class PricingController {

    private final PricingService pricing;
    private final OrderRepository orders;
    private final OrderMapper mapper;

    @GetMapping("/summary")
    public OrderSummary summary() {
        return mapper.toSummary(orders.findAll());
    }

    @GetMapping("/subtotal")
    public int subtotal() {
        return pricing.subtotalCents();
    }

    @GetMapping("/promo")
    public int promo(@RequestParam int priceCents, @RequestParam int budgetCents) {
        return pricing.applyPromotionsUntilBudget(priceCents, budgetCents, List.of());
    }

    @GetMapping("/instalments")
    public int instalments(@RequestParam int balanceCents, @RequestParam int monthlyCents) {
        return pricing.instalmentCount(balanceCents, monthlyCents);
    }
}
