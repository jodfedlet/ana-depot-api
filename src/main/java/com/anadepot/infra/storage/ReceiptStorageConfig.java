package com.anadepot.infra.storage;

import com.anadepot.core.payment.repository.ReceiptStorage;
import com.anadepot.infra.config.AnaProperties;
import com.anadepot.infra.payment.ManualPaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The private receipts bucket. It reuses the R2 account and credentials of the product-image store but ALWAYS a different bucket, and it has no public base URL: nothing in this
 * class (or the {@link ReceiptStorage} port) can produce a link to a receipt. Without the R2 credentials or without {@code ana.manual-payments.receipts-bucket} it stays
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
		var credentials = credentials(r2, manual);
		if (credentials.shared()) {
			log.warn("Payment receipts use the product-image R2 token: set R2_RECEIPTS_ACCESS_KEY_ID and R2_RECEIPTS_SECRET_ACCESS_KEY to a token limited to the receipts bucket (docs/storage-r2.md)");
		}
		log.info("Payment receipts: private bucket '{}' on {} ({} token)", bucket, r2.effectiveEndpoint(), credentials.shared() ? "shared" : "dedicated");
		return new ObjectStorageReceiptStorage(new R2ObjectStorage(r2.effectiveEndpoint(), "auto", bucket, credentials.accessKeyId(), credentials.secretAccessKey(), "https://receipts.invalid", r2.pathStyleAccess()));
	}

	record Credentials(String accessKeyId, String secretAccessKey, boolean shared) {

		@Override
		public String toString() {
			return "Credentials[redacted, shared=" + shared + "]";
		}
	}

	/** SEC-010: a dedicated receipts token when configured (both halves, and not the image token itself), otherwise the image token. Never logs a value. */
	static Credentials credentials(AnaProperties.R2 r2, ManualPaymentProperties manual) {
		var id = manual.receiptsAccessKeyId() == null ? "" : manual.receiptsAccessKeyId().strip();
		var secret = manual.receiptsSecretAccessKey() == null ? "" : manual.receiptsSecretAccessKey().strip();
		if (id.isEmpty() && secret.isEmpty()) {
			return new Credentials(r2.accessKeyId().strip(), r2.secretAccessKey().strip(), true);
		}
		if (id.isEmpty() || secret.isEmpty()) {
			throw new IllegalStateException("R2_RECEIPTS_ACCESS_KEY_ID and R2_RECEIPTS_SECRET_ACCESS_KEY must be set together (or both left empty)");
		}
		if (id.equals(r2.accessKeyId() == null ? "" : r2.accessKeyId().strip())) {
			throw new IllegalStateException("R2_RECEIPTS_ACCESS_KEY_ID is the product-image token: create a separate token limited to the receipts bucket, or leave both receipt variables empty");
		}
		return new Credentials(id, secret, false);
	}
}
