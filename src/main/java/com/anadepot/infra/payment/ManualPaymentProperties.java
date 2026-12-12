package com.anadepot.infra.payment;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * MonCash / NatCash receipts (docs/payments-manual.md). {@code receiptsBucket}: the PRIVATE bucket the receipts are stored in (same R2 account and credentials as the product images,
 * but a different bucket that is never published through a public domain); empty = receipts cannot be stored, so no manual payment method can be offered. {@code maxReceiptBytes}:
 * largest accepted receipt file. {@code receiptsAccessKeyId} / {@code receiptsSecretAccessKey} (SEC-010): an R2 token scoped to the receipts bucket only; when both are empty the
 * product-image token is reused (a warning is logged), so a leaked image token would also expose receipts.
 */
@ConfigurationProperties(prefix = "ana.manual-payments")
public record ManualPaymentProperties(String receiptsBucket, @DefaultValue("5242880") long maxReceiptBytes, String receiptsAccessKeyId, String receiptsSecretAccessKey) {

	/** Credentials: never printed. */
	@Override
	public String toString() {
		return "ManualPaymentProperties[receiptsBucket=" + receiptsBucket + ", maxReceiptBytes=" + maxReceiptBytes + ", receiptsCredentials=" + (receiptsAccessKeyId == null || receiptsAccessKeyId.isBlank() ? "shared" : "dedicated") + "]";
	}
}
