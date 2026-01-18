package com.example.shop.service;

import com.example.shop.model.Category;
import org.springframework.stereotype.Service;

/** Catalogue navigation. */
@Service
public class CatalogService {

    /**
     * [BUG] Depth of a category from the root, by walking parent links. If the
     * category data has a cycle (a parent chain that loops back — a real
     * data-integrity defect on a self-referential table), this never reaches the
     * root. A sound analyser cannot assume the chain is acyclic.
     */
    public int breadcrumbDepth(Category category) {
        int depth = 0;
        while (category != null) {
            depth++;
            category = category.getParent();
        }
        return depth;
    }

    /**
     * [CLEAN] Same walk, but capped at a maximum number of levels — so it terminates
     * even on malformed (cyclic) data. The fixed bound is the ranking function.
     */
    public int depthCapped(Category category, int maxLevels) {
        int depth = 0;
        for (int i = 0; i < maxLevels && category != null; i++) {
            depth++;
            category = category.getParent();
        }
        return depth;
    }
}
