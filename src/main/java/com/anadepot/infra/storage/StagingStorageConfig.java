package com.anadepot.infra.storage;

import com.anadepot.infra.config.AnaProperties;
import com.anadepot.infra.payment.ManualPaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The PRIVATE bucket temporary uploads go to: {@code ana.upload.private-bucket} (R2_UPLOADS_BUCKET_NAME), otherwise the private receipts bucket. With neither, or without
 * the R2 credentials, uploads are disabled. The public image bucket is never used, and naming it here stops the application.
 */
@Configuration
class StagingStorageConfig {

	private static final Logger log = LoggerFactory.getLogger(StagingStorageConfig.class);

	@Bean(destroyMethod = "close")
	ObjectStorageStagingStorage stagingStorage(AnaProperties properties, ManualPaymentProperties manual) {
		var r2 = properties.storage().r2();
		var bucket = bucket(properties.upload().privateBucket(), manual.receiptsBucket());
		if (bucket.isEmpty() || !r2.complete()) {
			if (r2.anySet()) {
				log.error("Uploads are disabled: {}", bucket.isEmpty() ? "no private bucket is named (R2_UPLOADS_BUCKET_NAME or R2_RECEIPTS_BUCKET_NAME)" : "Cloudflare R2 is incomplete, missing " + r2.missing());
			}
			return new ObjectStorageStagingStorage(null);
		}
		if (bucket.equalsIgnoreCase(r2.bucketName().strip())) {
			throw new IllegalStateException("The upload bucket (R2_UPLOADS_BUCKET_NAME) must be a private bucket, different from the public product-image bucket (R2_BUCKET_NAME)");
		}
		log.info("Temporary uploads: private bucket '{}'", bucket);
		return new ObjectStorageStagingStorage(new R2ObjectStorage(r2.effectiveEndpoint(), "auto", bucket, r2.accessKeyId().strip(), r2.secretAccessKey().strip(), "https://uploads.invalid", r2.pathStyleAccess()));
	}

	static String bucket(String uploadsBucket, String receiptsBucket) {
		if (uploadsBucket != null && !uploadsBucket.isBlank()) {
			return uploadsBucket.strip();
		}
		return receiptsBucket == null ? "" : receiptsBucket.strip();
	}
}
