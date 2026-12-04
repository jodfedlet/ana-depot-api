package com.anadepot.infra.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.notification.model.Notification;
import com.anadepot.core.notification.model.NotificationQuery;
import com.anadepot.core.notification.model.NotificationRequest;
import com.anadepot.core.notification.model.NotificationStatus;
import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.notification.repository.NotificationRepository;
import com.anadepot.core.notification.service.NotificationRecorder;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.repository.ManualPaymentRepository;
import com.anadepot.core.payment.service.ManualPaymentAdminService;
import com.anadepot.core.payment.service.ManualPaymentService;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.payment.service.PaymentMethodSettingsService;
import com.anadepot.core.reservation.model.Contact;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.reservation.service.SubmitReservationCommand;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.shared.money.Money;
import com.anadepot.core.shared.money.SupportedCurrency;
import com.anadepot.infra.AbstractIntegrationTest;
import com.anadepot.infra.storage.MinioSupport;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The customer messages of the MonCash / NatCash workflow, rendered and "sent" through the real dispatcher (scripted transport): content, French and Haitian Creole, what each message
 * may and may not say, retry after an outage, and deduplication. Delivery through a real SMTP provider is not part of this test (see SmtpMailTransportTest and docs/notifications.md).
 */
@Import(NotificationFlowIntegrationTest.ScriptedTransportConfig.class)
class ManualPaymentNotificationIntegrationTest extends AbstractIntegrationTest {

	static final String IMAGES = MinioSupport.newBucket("images");
	static final String RECEIPTS = MinioSupport.newBucket("receipts");
	static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4, 5, 6, 7, 8 };

	@DynamicPropertySource
	static void storage(DynamicPropertyRegistry registry) {
		registry.add("ana.storage.r2.endpoint", MinioSupport::endpoint);
		registry.add("ana.storage.r2.bucket-name", () -> IMAGES);
		registry.add("ana.storage.r2.access-key-id", () -> MinioSupport.ACCESS_KEY);
		registry.add("ana.storage.r2.secret-access-key", () -> MinioSupport.SECRET_KEY);
		registry.add("ana.storage.r2.public-base-url", () -> MinioSupport.endpoint() + "/" + IMAGES);
		registry.add("ana.manual-payments.receipts-bucket", () -> RECEIPTS);
	}

	@Autowired NotificationFlowIntegrationTest.Scripted transport;
	@Autowired NotificationDispatcher dispatcher;
	@Autowired NotificationRepository notifications;
	@Autowired NotificationRecorder recorder;
	@Autowired NotificationJpaRepository jpa;
	@Autowired PaymentMethodSettingsService methods;
	@Autowired ManualPaymentService customerSide;
	@Autowired ManualPaymentAdminService staffSide;
	@Autowired ManualPaymentRepository manualPayments;

	final Actor verifier = Actor.staff(UUID.randomUUID());
	Instant t0;
	long seed = System.nanoTime();

	@BeforeEach
	void setUp() {
		jpa.deleteAllInBatch();
		transport.reset();
		ensurePickupAvailable();
		var current = methods.list().stream().filter(m -> m.method() == PaymentMethod.MONCASH).findFirst().orElseThrow();
		methods.save(PaymentMethod.MONCASH, "+509 3712 3456", true, current.version(), verifier);
		t0 = Instant.now().plusSeconds(120);
	}

	Reservation reserve(String locale, String email) {
		var phone = "3" + String.format("%07d", (long) (Math.random() * 9_999_999));
		return reservations.submit(new SubmitReservationCommand(List.of(line(stockedMattress(100), 1, SupportedCurrency.HTG)), new Contact("Marie", "Exemple", "+509", phone, email), locale, PICKUP,
				Actor.guest(), key()).withPaymentMethod(PaymentMethod.MONCASH));
	}

	ReservationAccess access(Reservation r) {
		return new ReservationAccess(r.reference(), r.contact().phone(), null);
	}

	void sendReceipt(Reservation r) {
		var bytes = PNG.clone();
		bytes[8] = (byte) (++seed);
		bytes[9] = (byte) (seed >> 8);
		var ticket = customerSide.requestReceiptUpload(access(r), "image/png", bytes.length, key());
		var put = java.net.http.HttpRequest.newBuilder(java.net.URI.create(ticket.upload().url())).PUT(java.net.http.HttpRequest.BodyPublishers.ofByteArray(bytes));
		ticket.upload().headers().forEach(put::header);
		try (var http = java.net.http.HttpClient.newHttpClient()) {
			assertThat(http.send(put.build(), java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
		} catch (java.io.IOException | InterruptedException e) {
			throw new AssertionError(e);
		}
		customerSide.completeReceiptUpload(access(r), ticket.uploadId());
	}

	UUID paymentOf(Reservation r) {
		return manualPayments.findByReservation(r.id()).orElseThrow().id();
	}

	void drain() {
		for (int i = 0; i < 50; i++) {
			if (dispatcher.dispatchOnce(t0) == 0) {
				return;
			}
		}
	}

	List<Notification> rows(Reservation r) {
		return notifications.list(new NotificationQuery(null, null, r.id()), new PageRequest(0, 100)).items();
	}

	List<OutgoingMail> mails(Reservation r, String subjectPart) {
		return transport.sent.stream().filter(m -> m.subject().contains(r.reference()) && m.subject().contains(subjectPart)).toList();
	}

	@Test
	void everyStepOfTheFrenchJourneyIsAnnouncedWithTheRightWordsAndNeverClaimsAnUnconfirmedPayment() {
		var r = reserve("fr", "marie@example.com");
		sendReceipt(r);
		staffSide.startReview(paymentOf(r), verifier, key());
		staffSide.reject(paymentOf(r), "Le montant du reçu est incorrect.", true, verifier, key());
		sendReceipt(r);
		staffSide.requestResubmission(paymentOf(r), "La photo est floue.", verifier, key());
		sendReceipt(r);
		staffSide.confirm(paymentOf(r), Money.of("25000.00", SupportedCurrency.HTG), verifier, key());
		drain();

		var instructions = mails(r, "Instructions de paiement").getFirst();
		assertThat(instructions.to()).isEqualTo("marie@example.com");
		assertThat(instructions.html()).contains("MonCash", "25\u00a0000,00\u00a0HTG", "+509 3712 3456", "Ouvrez l’application MonCash", "Envoyez exactement 25\u00a0000,00\u00a0HTG au numéro +509 3712 3456", "reçu",
				"ne confirme pas le paiement");
		assertThat(instructions.text()).contains("+509 3712 3456", "25\u00a0000,00\u00a0HTG", "ne confirme pas le paiement");

		var submitted = mails(r, "Reçu bien reçu");
		assertThat(submitted).hasSize(3);                                          // one per receipt: three receipts were sent
		for (var mail : submitted) {
			assertThat(mail.html()).contains("n’est pas encore confirmé").doesNotContain("+509 3712 3456");   // the number belongs to the instructions only
			assertThat(mail.html()).doesNotContain("Nous avons bien reçu votre paiement");
		}

		var review = mails(r, "Paiement en cours de vérification").getFirst();
		assertThat(review.html()).contains("en cours de vérification", "pas encore confirmé").doesNotContain("Nous avons bien reçu votre paiement");

		var rejected = mails(r, "Reçu non accepté").getFirst();
		assertThat(rejected.html()).contains("Le montant du reçu est incorrect.", "pas annulée", "nouveau reçu").doesNotContain("+509 3712 3456");
		assertThat(rejected.text()).contains("Le montant du reçu est incorrect.");

		var resubmission = mails(r, "Un nouveau reçu est nécessaire").getFirst();
		assertThat(resubmission.html()).contains("La photo est floue.", "reçu corrigé");

		var confirmed = mails(r, "Paiement reçu").getFirst();
		assertThat(confirmed.html()).contains("25\u00a0000,00\u00a0HTG", "MonCash", "Réglé").doesNotContain("Espèces", "Carte en ligne");
		assertThat(rows(r)).allMatch(n -> n.status() == NotificationStatus.SENT && n.attempts() == 1);
		assertThat(transport.perNotification.values()).allMatch(c -> c == 1);
	}

	@Test
	void theHaitianCreoleJourneyIsTranslatedEverywhere() {
		var r = reserve("ht", "marie@example.com");
		sendReceipt(r);
		staffSide.startReview(paymentOf(r), verifier, key());
		staffSide.reject(paymentOf(r), "Montan resi a pa bon.", true, verifier, key());
		sendReceipt(r);
		staffSide.requestResubmission(paymentOf(r), "Foto a pa klè.", verifier, key());
		sendReceipt(r);
		staffSide.confirm(paymentOf(r), Money.of("25000.00", SupportedCurrency.HTG), verifier, key());
		drain();
		var all = transport.sent.stream().filter(m -> m.subject().contains(r.reference())).toList();
		assertThat(all).hasSize(9);   // submitted, instructions, three receipts, review, rejection, correction request, payment received
		assertThat(all).extracting(OutgoingMail::subject).anyMatch(s -> s.startsWith("Enstriksyon pou peman")).anyMatch(s -> s.startsWith("Nou resevwa resi a"))
				.anyMatch(s -> s.startsWith("Peman an ap verifye")).anyMatch(s -> s.startsWith("Resi a pa aksepte")).anyMatch(s -> s.startsWith("Nou bezwen yon nouvo resi"));
		var instructions = mails(r, "Enstriksyon pou peman").getFirst();
		assertThat(instructions.html()).contains("Kijan pou w peye", "Louvri aplikasyon MonCash", "+509 3712 3456", "25\u00a0000,00\u00a0HTG", "pa konfime peman an");
		assertThat(mails(r, "Resi a pa aksepte").getFirst().html()).contains("Montan resi a pa bon.", "Rezon");
		assertThat(mails(r, "Nou bezwen yon nouvo resi").getFirst().html()).contains("Foto a pa klè.");
		for (var mail : all) {
			assertThat(mail.html()).doesNotContain("Votre ").doesNotContain("Bonjour,");   // no French leaks into a Creole message
		}
	}

	@Test
	void anSmtpOutageNeverLosesTheMessage_andNothingIsSentTwice() {
		var r = reserve("fr", "marie@example.com");
		sendReceipt(r);
		staffSide.reject(paymentOf(r), "Illisible", true, verifier, key());
		transport.failure = m -> new MailFailure("smtp_unavailable", false, null);
		dispatcher.dispatchOnce(t0);
		var waiting = rows(r).stream().filter(n -> n.type() == NotificationType.MANUAL_PAYMENT_REJECTED).findFirst().orElseThrow();
		assertThat(waiting.status()).isEqualTo(NotificationStatus.RETRY);          // recoverable: the business operation itself is untouched
		assertThat(manualPayments.find(paymentOf(r)).orElseThrow().status().name()).isEqualTo("REJECTED");
		transport.failure = m -> null;
		for (int i = 0; i < 6; i++) {
			dispatcher.dispatchOnce(t0.plusSeconds(600L * (i + 1)));
		}
		assertThat(rows(r)).allMatch(n -> n.status() == NotificationStatus.SENT);
		assertThat(mails(r, "Reçu non accepté")).hasSize(1);
		assertThat(transport.perNotification.values()).allMatch(c -> c == 1);
	}

	@Test
	void theRejectionIsStillReportedWhenTheCustomerAlreadySentANewReceiptBeforeItWasDelivered() {
		var r = reserve("fr", "marie@example.com");
		sendReceipt(r);
		staffSide.reject(paymentOf(r), "Mauvais montant", true, verifier, key());
		sendReceipt(r);                                                            // the state moved on before the mail went out
		drain();
		assertThat(mails(r, "Reçu non accepté")).hasSize(1);
		assertThat(mails(r, "Reçu non accepté").getFirst().html()).contains("Mauvais montant");
	}

	@Test
	void askingTwiceForTheSameBusinessFactCreatesOneMessage() {
		var r = reserve("fr", "marie@example.com");
		sendReceipt(r);
		staffSide.reject(paymentOf(r), "Illisible", true, verifier, key());
		var event = manualPayments.events(paymentOf(r)).stream().filter(e -> e.type().name().equals("REJECTED")).findFirst().orElseThrow();
		long before = rows(r).stream().filter(n -> n.type() == NotificationType.MANUAL_PAYMENT_REJECTED).count();
		recorder.record(NotificationRequest.manualPayment(NotificationType.MANUAL_PAYMENT_REJECTED, r.id(), event.id(), "fr", "marie@example.com"));
		recorder.record(NotificationRequest.manualPayment(NotificationType.MANUAL_PAYMENT_REJECTED, r.id(), event.id(), "fr", "marie@example.com"));
		assertThat(rows(r).stream().filter(n -> n.type() == NotificationType.MANUAL_PAYMENT_REJECTED).count()).isEqualTo(before).isEqualTo(1);
	}

	@Test
	void aGuestWithoutAnAddressIsNotClaimedToHaveBeenNotified() {
		var r = reserve("fr", null);
		sendReceipt(r);
		drain();
		assertThat(rows(r)).allMatch(n -> n.status() == NotificationStatus.SKIPPED_NO_RECIPIENT);   // visible to staff as skipped, never "sent"
		assertThat(transport.sent).noneMatch(m -> m.subject().contains(r.reference()));
	}

	@Test
	void instructionsForAReservationThatEndedBeforeTheyWereSentAreNotSent() {
		var r = reserve("fr", "marie@example.com");
		reservations.cancel(r.id(), staff, "stock error", null);
		drain();
		assertThat(mails(r, "Instructions de paiement")).isEmpty();                 // paying a cancelled reservation would be wrong
		assertThat(mails(r, "annulée")).isNotEmpty();
	}
}
