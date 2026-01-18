package com.example.shop.endpoint.rest.controller;

import com.example.shop.model.Category;
import com.example.shop.service.CatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/catalog")
@RequiredArgsConstructor
public class CatalogController {

    private final CatalogService catalog;

    @GetMapping("/depth")
    public int depth(@RequestParam String name) {
        Category category = new Category(name);
        return catalog.breadcrumbDepth(category);
    }

    @GetMapping("/depth-capped")
    public int depthCapped(@RequestParam String name, @RequestParam int maxLevels) {
        Category category = new Category(name);
        return catalog.depthCapped(category, maxLevels);
    }
}
