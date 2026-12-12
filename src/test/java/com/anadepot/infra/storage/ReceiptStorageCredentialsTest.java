package com.anadepot.infra.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.infra.config.AnaProperties;
import com.anadepot.infra.payment.ManualPaymentProperties;
import org.junit.jupiter.api.Test;

/** SEC-010 regression: the private receipts bucket can (and should) use its own R2 token; a half-set or reused token is refused at start-up. No value is ever printed. */
class ReceiptStorageCredentialsTest {

	private static final AnaProperties.R2 IMAGES = new AnaProperties.R2("acct", "images", "image-key-id", "image-secret", null, "https://cdn.example", true);

	@Test
	void aDedicatedTokenIsUsedWhenBothHalvesAreSet() {
		var c = ReceiptStorageConfig.credentials(IMAGES, new ManualPaymentProperties("receipts", 5_000_000, " receipt-key-id ", "receipt-secret"));
		assertThat(c.shared()).isFalse();
		assertThat(c.accessKeyId()).isEqualTo("receipt-key-id");
		assertThat(c.toString()).doesNotContain("receipt-key-id", "receipt-secret");
	}

	@Test
	void withoutOneTheImageTokenIsReusedAndReportedAsShared() {
		var c = ReceiptStorageConfig.credentials(IMAGES, new ManualPaymentProperties("receipts", 5_000_000, null, " "));
		assertThat(c.shared()).isTrue();
		assertThat(c.accessKeyId()).isEqualTo("image-key-id");
	}

	@Test
	void aHalfSetOrReusedTokenIsRefusedWithoutEchoingIt() {
		assertThatThrownBy(() -> ReceiptStorageConfig.credentials(IMAGES, new ManualPaymentProperties("receipts", 5_000_000, "receipt-key-id", null)))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("together").message().doesNotContain("receipt-key-id");
		assertThatThrownBy(() -> ReceiptStorageConfig.credentials(IMAGES, new ManualPaymentProperties("receipts", 5_000_000, "image-key-id", "other-secret")))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("separate token").message().doesNotContain("image-key-id", "other-secret");
	}

	@Test
	void theirPropertiesNeverPrintTheToken() {
		assertThat(new ManualPaymentProperties("receipts", 1, "receipt-key-id", "receipt-secret").toString()).doesNotContain("receipt-key-id", "receipt-secret");
	}
}
