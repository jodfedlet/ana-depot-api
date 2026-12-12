package com.anadepot.infra.payment;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** SEC-015 regression: the receipt upload refuses a phone number in the query string (it would be written to proxy, CDN and access logs). */
class ReceiptPhoneQueryTest {

	@Test
	void aPhoneInTheQueryStringIsDetectedWhateverItsSpelling() {
		assertThat(ManualPaymentController.phoneInQuery("phone=37000000")).isTrue();
		assertThat(ManualPaymentController.phoneInQuery("a=1&PHONE=3")).isTrue();
		assertThat(ManualPaymentController.phoneInQuery("ph%6Fne=3")).isTrue();
		assertThat(ManualPaymentController.phoneInQuery("phone")).isTrue();
	}

	@Test
	void otherParametersAreNotAPhone() {
		assertThat(ManualPaymentController.phoneInQuery(null)).isFalse();
		assertThat(ManualPaymentController.phoneInQuery("")).isFalse();
		assertThat(ManualPaymentController.phoneInQuery("telephoneNote=1&lang=fr")).isFalse();
	}
}
