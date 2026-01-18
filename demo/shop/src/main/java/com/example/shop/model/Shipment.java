package com.example.shop.model;

/** Tracking state of a shipment, as reported by a carrier. */
public interface Shipment {
    boolean isShipped();
    boolean isPending();
}
