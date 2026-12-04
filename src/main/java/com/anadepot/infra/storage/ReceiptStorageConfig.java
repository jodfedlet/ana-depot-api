package com.anadepot.infra.storage;

import com.anadepot.core.payment.repository.ReceiptStorage;
import com.anadepot.infra.config.AnaProperties;
import com.anadepot.infra.payment.ManualPaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The private receipts bucket. It reuses the R2 account and credentials of the product-image store but ALWAYS a different bucket, and it has no public base URL: the only link
 * to a receipt is a short-lived presigned download issued after an ownership or staff check. Without the R2 credentials or without {@code ana.manual-payments.receipts-bucket} it stays
 * fail-closed: {@code configured()} is false and the administration refuses to enable MonCash / NatCash.
 */
@Configuration
class ReceiptStorageConfig {

	private static final Logger log = LoggerFactory.getLogger(ReceiptStorageConfig.class);

	@Bean(destroyMethod = "close")
	ReceiptStorage receiptStorage(AnaProperties properties, ManualPaymentProperties manual) {
		var r2 = properties.storage().r2();
		var bucket = manual.receiptsBucket() == null ? "" : manual.receiptsBucket().strip();
		if (bucket.isEmpty() || !r2.complete()) {
			if (!bucket.isEmpty()) {
				log.error("A receipts bucket is named but the Cloudflare R2 credentials are incomplete; receipts stay disabled. Missing: {}", r2.missing());
			}
			return new ObjectStorageReceiptStorage(null);
		}
		if (bucket.equalsIgnoreCase(r2.bucketName() == null ? "" : r2.bucketName().strip())) {
			throw new IllegalStateException("ana.manual-payments.receipts-bucket must be a different bucket from the public product-image bucket (R2_BUCKET_NAME): receipts must never be publicly readable");
		}
		log.info("Payment receipts: private bucket '{}' on {}", bucket, r2.effectiveEndpoint());
		return new ObjectStorageReceiptStorage(new R2ObjectStorage(r2.effectiveEndpoint(), "auto", bucket, r2.accessKeyId().strip(), r2.secretAccessKey().strip(), "https://receipts.invalid", r2.pathStyleAccess()));
	}
}
