package com.anadepot.infra.payment;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * MonCash / NatCash receipts (docs/payments-manual.md). {@code receiptsBucket}: the PRIVATE bucket the receipts are stored in (same R2 account and credentials as the product images,
 * but a different bucket that is never published through a public domain); empty = receipts cannot be stored, so no manual payment method can be offered. {@code maxReceiptBytes}:
 * largest accepted receipt file. {@code downloadUrlTtl}: how long the presigned link to a receipt stays valid.
 */
@ConfigurationProperties(prefix = "ana.manual-payments")
public record ManualPaymentProperties(String receiptsBucket, @DefaultValue("5242880") long maxReceiptBytes, @DefaultValue("PT60S") java.time.Duration downloadUrlTtl) {
}
