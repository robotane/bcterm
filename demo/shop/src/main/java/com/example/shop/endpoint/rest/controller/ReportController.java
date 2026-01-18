package com.example.shop.endpoint.rest.controller;

import com.example.shop.model.LineItem;
import com.example.shop.repository.OrderRepository;
import com.example.shop.service.ReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/reports")
@RequiredArgsConstructor
public class ReportController {

    private final ReportService reports;
    private final OrderRepository orders;

    @GetMapping("/pages")
    public int pages(@RequestParam int totalRows, @RequestParam int pageSize) {
        return reports.pageCount(totalRows, pageSize);
    }

    @GetMapping("/expensive")
    public LineItem expensive(@RequestParam int thresholdCents) {
        return reports.firstAtOrAbove(orders.findAll(), thresholdCents);
    }
}
