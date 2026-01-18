package com.example.shop.service;

import com.example.shop.model.Component;
import com.example.shop.model.Shipment;
import java.util.Deque;
import org.springframework.stereotype.Service;

/** Order fulfilment: BOM explosion and shipment polling. */
@Service
public class FulfillmentService {

    /**
     * [BUG] Explode a bill of materials into its leaf parts using a worklist. A
     * well-formed BOM is a DAG, but if a part (transitively) lists itself as a
     * sub-part — a real data-entry defect — the worklist is fed faster than it
     * drains and never empties. No visited-set guards against a cyclic BOM.
     */
    public int explodeBillOfMaterials(Deque<Component> work) {
        int explodedLines = 0;
        while (!work.isEmpty()) {
            Component part = work.poll();
            explodedLines++;
            for (Component child : part.getParts()) {
                work.add(child);
            }
        }
        return explodedLines;
    }

    /**
     * [BUG] Poll a carrier until the shipment is shipped, within a check budget. On
     * a "pending" reply it retries WITHOUT consuming a check, so a shipment stuck in
     * pending makes the poller spin. Real bug: the budget decrement is on the wrong
     * side of the branch.
     */
    public int pollUntilShipped(Shipment shipment, int maxChecks) {
        int checks = 0;
        while (checks < maxChecks) {
            if (shipment.isShipped()) {
                return checks;
            }
            if (shipment.isPending()) {
                continue;
            }
            checks++;
        }
        return -1;
    }
}
