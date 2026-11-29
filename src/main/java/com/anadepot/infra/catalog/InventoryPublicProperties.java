package com.anadepot.infra.catalog;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** How the public catalog describes stock. The exact quantity is never part of this. */
@ConfigurationProperties(prefix = "ana.inventory")
public record InventoryPublicProperties(@DefaultValue("3") int publicLowStockThreshold) {
}
