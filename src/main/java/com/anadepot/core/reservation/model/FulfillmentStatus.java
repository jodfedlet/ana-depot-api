package com.anadepot.core.reservation.model;

/** Where the goods are, apart from the order's own status and its payment. Derived from the order, never stored twice. */
public enum FulfillmentStatus {
	NOT_STARTED, PREPARING, READY_FOR_PICKUP, READY_FOR_DISPATCH, OUT_FOR_DELIVERY, PICKED_UP, DELIVERED, CANCELLED
}
