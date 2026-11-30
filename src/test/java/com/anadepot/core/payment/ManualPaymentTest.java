package com.anadepot.core.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentStatus;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.money.Money;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The state machine: no way to CONFIRMED except through a submitted receipt and a staff decision, and no second decision. */
class ManualPaymentTest {

	static final Instant T = Instant.parse("2026-11-29T12:00:00Z");
	static final UUID STAFF = UUID.randomUUID();
	static final Money DUE = Money.of("25000.00", SupportedCurrency.HTG);

	static ManualPayment issued() {
		return ManualPayment.issue(UUID.randomUUID(), PaymentMethod.MONCASH, DUE, "+50937123456", T);
	}

	static ManualPayment submitted() {
		var p = issued();
		p.submitReceipt(UUID.randomUUID(), T);
		return p;
	}

	static void assertCode(Runnable action, String code) {
		assertThatThrownBy(action::run).isInstanceOfSatisfying(DomainRuleViolation.class, e -> assertThat(e.code()).isEqualTo(code));
	}

	@Test
	void instructionsFreezeTheMethodTheAmountAndTheNumber() {
		var p = issued();
		assertThat(p.status()).isEqualTo(ManualPaymentStatus.AWAITING_PAYMENT);
		assertThat(p.expected()).isEqualTo(DUE);
		assertThat(p.recipientPhone()).isEqualTo("+50937123456");
		assertThat(p.canSubmitReceipt()).isTrue();
	}

	@Test
	void onlyMonCashAndNatCashAreIssuedAndNothingFreeIsPaid() {
		assertCode(() -> ManualPayment.issue(UUID.randomUUID(), PaymentMethod.CASH_AT_PICKUP, DUE, "+50937123456", T), "payment_method_unavailable");
		assertCode(() -> ManualPayment.issue(UUID.randomUUID(), PaymentMethod.STRIPE_CHECKOUT, DUE, "+50937123456", T), "payment_method_unavailable");
		assertCode(() -> ManualPayment.issue(UUID.randomUUID(), PaymentMethod.NATCASH, Money.zero(SupportedCurrency.HTG), "+50937123456", T), "amount_invalid");
	}

	@Test
	void aReceiptIsNotAConfirmationAndNothingCanBeConfirmedWithoutOne() {
		var p = issued();
		assertCode(() -> p.confirm(STAFF, T, DUE, UUID.randomUUID()), "invalid_status");   // awaiting payment: nothing to verify
		p.submitReceipt(UUID.randomUUID(), T);
		assertThat(p.status()).isEqualTo(ManualPaymentStatus.RECEIPT_SUBMITTED);
		assertThat(p.verified()).isNull();
		assertThat(p.ledgerPaymentId()).isNull();
	}

	@Test
	void confirmingRecordsWhoWhenHowMuchAndOnlyOnce() {
		var p = submitted();
		p.startReview(STAFF, T);
		p.confirm(STAFF, T.plusSeconds(60), DUE, UUID.randomUUID());
		assertThat(p.status()).isEqualTo(ManualPaymentStatus.CONFIRMED);
		assertThat(p.decidedBy()).isEqualTo(STAFF);
		assertThat(p.decidedAt()).isEqualTo(T.plusSeconds(60));
		assertThat(p.verified()).isEqualTo(DUE);
		assertThat(p.ledgerPaymentId()).isNotNull();
		assertCode(() -> p.confirm(STAFF, T, DUE, UUID.randomUUID()), "invalid_status");          // duplicate confirmation
		assertCode(() -> p.reject(STAFF, T, "late", true), "invalid_status");                      // a confirmed payment is never rejected
		assertCode(() -> p.requestResubmission(STAFF, T, "late"), "invalid_status");
		assertCode(() -> p.submitReceipt(UUID.randomUUID(), T), "invalid_status");
		assertThat(p.canSubmitReceipt()).isFalse();
	}

	@Test
	void theVerifiedAmountMustEqualTheAmountDueExactly() {
		var p = submitted();
		assertCode(() -> p.confirm(STAFF, T, Money.of("24999.99", SupportedCurrency.HTG), UUID.randomUUID()), "amount_mismatch");
		assertCode(() -> p.confirm(STAFF, T, Money.of("25000.00", SupportedCurrency.USD), UUID.randomUUID()), "amount_mismatch");   // never another currency, never converted
		assertThat(p.status()).isEqualTo(ManualPaymentStatus.RECEIPT_SUBMITTED);
	}

	@Test
	void aRejectionNeedsAReasonAndAllowsOrForbidsAnotherReceipt() {
		var p = submitted();
		assertCode(() -> p.reject(STAFF, T, "  ", true), "reason_required");
		assertCode(() -> p.reject(STAFF, T, "x".repeat(ManualPayment.MAX_REASON + 1), true), "reason_too_long");
		p.reject(STAFF, T, " Montant illisible ", true);
		assertThat(p.status()).isEqualTo(ManualPaymentStatus.REJECTED);
		assertThat(p.reason()).isEqualTo("Montant illisible");
		assertThat(p.canSubmitReceipt()).isTrue();
		p.submitReceipt(UUID.randomUUID(), T);
		assertThat(p.status()).isEqualTo(ManualPaymentStatus.RECEIPT_SUBMITTED);
		assertThat(p.reason()).isNull();

		var final_ = submitted();
		final_.reject(STAFF, T, "Fraude", false);
		assertThat(final_.canSubmitReceipt()).isFalse();
		assertCode(() -> final_.submitReceipt(UUID.randomUUID(), T), "invalid_status");
	}

	@Test
	void aCorrectedReceiptCanBeRequestedAndSent() {
		var p = submitted();
		p.startReview(STAFF, T);
		p.requestResubmission(STAFF, T, "Photo floue");
		assertThat(p.status()).isEqualTo(ManualPaymentStatus.RESUBMISSION_REQUIRED);
		assertThat(p.canSubmitReceipt()).isTrue();
		assertThat(p.isResubmission()).isTrue();
		p.submitReceipt(UUID.randomUUID(), T);
		assertThat(p.receiptCount()).isEqualTo(2);
	}

	@Test
	void reviewStartsOnlyFromASubmittedReceipt() {
		var p = issued();
		assertCode(() -> p.startReview(STAFF, T), "invalid_status");
		p.submitReceipt(UUID.randomUUID(), T);
		p.startReview(STAFF, T);
		assertCode(() -> p.startReview(UUID.randomUUID(), T), "invalid_status");   // already taken
		assertThat(p.reviewStartedBy()).isEqualTo(STAFF);
	}

	@Test
	void theNumberOfReceiptsIsBounded() {
		var p = issued();
		for (int i = 0; i < ManualPayment.MAX_RECEIPTS; i++) {
			p.submitReceipt(UUID.randomUUID(), T);
			if (i < ManualPayment.MAX_RECEIPTS - 1) {
				p.requestResubmission(STAFF, T, "again");
			}
		}
		p.reject(STAFF, T, "again", true);
		assertThat(p.canSubmitReceipt()).isFalse();
		assertCode(() -> p.submitReceipt(UUID.randomUUID(), T), "receipt_limit_reached");
	}

	@Test
	void whenTheReservationEndsAnUnclaimedRequestIsClosedAndAClaimedOneIsFlaggedForStaff() {
		var awaiting = issued();
		assertThat(awaiting.onReservationClosed(T)).isEqualTo(ManualPayment.ClosureOutcome.CANCELLED);
		assertThat(awaiting.status()).isEqualTo(ManualPaymentStatus.CANCELLED);
		assertThat(awaiting.canSubmitReceipt()).isFalse();
		assertThat(awaiting.onReservationClosed(T)).isEqualTo(ManualPayment.ClosureOutcome.UNCHANGED);

		var claimed = submitted();
		assertThat(claimed.onReservationClosed(T)).isEqualTo(ManualPayment.ClosureOutcome.NEEDS_ATTENTION);
		assertThat(claimed.status()).isEqualTo(ManualPaymentStatus.RECEIPT_SUBMITTED);   // staff still decide
		assertThat(claimed.requiresAttention()).isTrue();
		assertThat(claimed.onReservationClosed(T)).isEqualTo(ManualPayment.ClosureOutcome.UNCHANGED);

		var paid = submitted();
		paid.confirm(STAFF, T, DUE, UUID.randomUUID());
		assertThat(paid.onReservationClosed(T)).isEqualTo(ManualPayment.ClosureOutcome.NEEDS_ATTENTION);
		assertThat(paid.status()).isEqualTo(ManualPaymentStatus.CONFIRMED);
	}
}
