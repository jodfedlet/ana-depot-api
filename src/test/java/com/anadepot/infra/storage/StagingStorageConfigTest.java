package com.anadepot.infra.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.infra.config.AnaProperties;
import com.anadepot.infra.payment.ManualPaymentProperties;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Which bucket temporary uploads use: the uploads bucket, else the private receipts bucket, else none. Never the public image bucket. */
class StagingStorageConfigTest {

	private static final AnaProperties.R2 R2 = new AnaProperties.R2("0123456789abcdef", "public-images", "key-id", "secret", null, "https://images.example.test", true);

	private static ObjectStorageStagingStorage staging(String uploads, String receipts) {
		var upload = new AnaProperties.Upload(Duration.ofMinutes(10), 1000, List.of("image/jpeg"), Duration.ofHours(1), Duration.ofMinutes(15), uploads);
		var properties = new AnaProperties(null, null, null, null, upload, new AnaProperties.Storage(R2), null);
		return new StagingStorageConfig().stagingStorage(properties, new ManualPaymentProperties(receipts, 1000, Duration.ofMinutes(1)));
	}

	@Test
	void theUploadsBucketComesFirstThenTheReceiptsBucketOnly() {
		assertThat(StagingStorageConfig.bucket(" uploads ", "receipts")).isEqualTo("uploads");
		assertThat(StagingStorageConfig.bucket("", "receipts")).isEqualTo("receipts");
		assertThat(StagingStorageConfig.bucket(null, null)).isEmpty();
	}

	@Test
	void withoutAPrivateBucketUploadsAreDisabled_theyNeverFallBackToThePublicOne() {
		try (var none = staging("", "")) {
			assertThat(none.configured()).isFalse();
			assertThatThrownBy(() -> none.presignPut("x", "image/jpeg", 1, Duration.ofMinutes(1))).extracting("code").isEqualTo("storage_not_configured");
		}
		try (var receiptsOnly = staging(null, "private-receipts")) {
			assertThat(receiptsOnly.presignPut("x", "image/jpeg", 1, Duration.ofMinutes(1)).url()).contains("/private-receipts/x?").doesNotContain("public-images");
		}
	}

	@Test
	void namingThePublicBucketStopsTheApplication() {
		assertThatThrownBy(() -> staging("public-images", "private-receipts")).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> staging("", "PUBLIC-IMAGES")).isInstanceOf(IllegalStateException.class);
	}
}
