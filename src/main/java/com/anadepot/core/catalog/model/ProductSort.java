package com.anadepot.core.catalog.model;

public enum ProductSort {
	/** Full-text relevance (only meaningful with a search text; otherwise equals NEWEST). */
	RELEVANCE, NEWEST, NAME, PRICE_ASC, PRICE_DESC,
	/** Units sold over the last 90 days in orders that stood (not rejected, cancelled or expired), most first. Only products ordered in that window are listed: "most ordered" never names a product nobody ordered. */
	POPULAR
}
