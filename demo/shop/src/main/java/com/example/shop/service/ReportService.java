package com.example.shop.service;

import com.example.shop.model.LineItem;
import java.util.List;
import org.springframework.stereotype.Service;

/** Reporting helpers over order data. */
@Service
public class ReportService {

    /**
     * [BUG] Number of pages a report spans. The page size comes from a request
     * parameter; if it is 0 (or negative) the row index never advances and the
     * count loops forever. Real off-by-config bug — the same shape POJA's generated
     * ListGrouper has.
     */
    public int pageCount(int totalRows, int pageSize) {
        int pages = 0;
        for (int row = 0; row < totalRows; row += pageSize) {
            pages++;
        }
        return pages;
    }

    /** [CLEAN] First line at or above a price threshold, by linear scan. */
    public LineItem firstAtOrAbove(List<LineItem> lines, int thresholdCents) {
        for (LineItem line : lines) {
            if (line.getUnitPriceCents() >= thresholdCents) {
                return line;
            }
        }
        return null;
    }
}
