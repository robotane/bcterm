package com.example.shop.endpoint.rest.dto;

import com.example.shop.model.LineItem;
import java.util.List;
import org.springframework.stereotype.Component;

/** Maps domain order lines to their REST summary. */
@Component
public class OrderMapper {

    /** [CLEAN] Fold the cart into a summary by a single pass over the lines. */
    public OrderSummary toSummary(List<LineItem> lines) {
        int total = 0;
        int count = 0;
        for (LineItem line : lines) {
            total += line.getUnitPriceCents() * line.getQuantity();
            count++;
        }
        return new OrderSummary(total, count);
    }
}
