package com.anadepot.core.delivery.model;

/** ACTIVE: covered and taking orders. PAUSED: covered, but not taking orders for now (the customer is told). INACTIVE: not covered at all. */
public enum ZoneStatus {
	ACTIVE, PAUSED, INACTIVE
}
