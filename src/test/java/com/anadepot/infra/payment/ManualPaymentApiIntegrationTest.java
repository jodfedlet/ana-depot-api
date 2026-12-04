package com.anadepot.infra.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.core.catalog.model.Product;
import com.anadepot.core.notification.model.NotificationQuery;
import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.notification.repository.NotificationRepository;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.repository.PaymentRepository;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.staff.model.StaffRole;
import com.anadepot.infra.reservation.ReservationHttpSupport;
import com.anadepot.infra.storage.MinioSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;

/**
 * MonCash / NatCash end to end through the real HTTP layer, the real security chain, the real use cases and PostgreSQL, and a REAL S3-compatible object store (MinIO in Testcontainers)
 * behind the real receipt-storage adapter. S3-compatible, NOT Cloudflare R2. Authentication uses locally generated test keys: this is NOT a Supabase integration test (the browser suites do that).
 */
class ManualPaymentApiIntegrationTest extends ReservationHttpSupport {

	static final String IMAGES = MinioSupport.newBucket("images");
	static final String RECEIPTS = MinioSupport.newBucket("receipts");
	static final int MAX_RECEIPT = 50_000;

	@DynamicPropertySource
	static void storage(DynamicPropertyRegistry registry) {
		registry.add("ana.storage.r2.endpoint", MinioSupport::endpoint);
		registry.add("ana.storage.r2.bucket-name", () -> IMAGES);
		registry.add("ana.storage.r2.access-key-id", () -> MinioSupport.ACCESS_KEY);
		registry.add("ana.storage.r2.secret-access-key", () -> MinioSupport.SECRET_KEY);
		registry.add("ana.storage.r2.public-base-url", () -> MinioSupport.endpoint() + "/" + IMAGES);
		registry.add("ana.manual-payments.receipts-bucket", () -> RECEIPTS);
		registry.add("ana.manual-payments.max-receipt-bytes", () -> String.valueOf(MAX_RECEIPT));
	}

	@Autowired PaymentRepository ledger;
	@Autowired NotificationRepository notifications;
	@Autowired ManualPaymentReceiptJpaRepository receiptRows;
	@Autowired com.anadepot.core.payment.repository.ReceiptStorage receiptStorage;
	@Autowired com.anadepot.core.payment.repository.ManualPaymentRepository manualPayments;

	String owner;
	String manager;
	UUID managerId;
	String counterStaff;
	Product mattress;

	@BeforeEach
	void setUp() throws Exception {
		ensurePickupAvailable();
		mattress = stockedMattress(1000);
		owner = newStaffToken();
		managerId = UUID.randomUUID();
		staffDirectory.grant(managerId, null, "payment verifier", StaffRole.MANAGER);
		manager = token(managerId);
		counterStaff = newStaffToken(StaffRole.STAFF);
		configure("MONCASH", "+509 3712 3456", true);
		configure("NATCASH", "+509 4412 3456", true);
	}

	// ---- helpers ------------------------------------------------------------------------------------------------

	JsonNode settings() throws Exception {
		return body(get("/api/v1/admin/settings/payment-methods", owner).andExpect(status().isOk()).andReturn());
	}

	long versionOf(String method) throws Exception {
		for (var m : settings().get("methods")) {
			if (m.get("method").asString().equals(method)) {
				return m.get("version").asLong();
			}
		}
		throw new AssertionError(method);
	}

	ResultActions putMethod(String method, Map<String, Object> body, String bearer) throws Exception {
		return put("/api/v1/admin/settings/payment-methods/" + method, body, bearer);
	}

	void configure(String method, String phone, boolean enabled) throws Exception {
		var body = new LinkedHashMap<String, Object>();
		body.put("phone", phone);
		body.put("enabled", enabled);
		body.put("version", versionOf(method));
		putMethod(method, body, owner).andExpect(status().isOk());
	}

	void clear(String method) throws Exception {
		send(MockMvcRequestBuilders.delete("/api/v1/admin/settings/payment-methods/" + method + "?version=" + versionOf(method)), owner).andExpect(status().isOk());
	}

	record Reserved(JsonNode view, String reference, String phone, UUID id) {
	}

	Reserved reserve(String paymentMethod) throws Exception {
		var phone = freshPhone();
		var request = request(phone, line(mattress, 1, "HTG"));
		if (paymentMethod != null) {
			request.put("paymentMethod", paymentMethod);
		}
		var view = reserve(request, null);
		return new Reserved(view, view.get("reference").asString(), phone, UUID.fromString(view.get("id").asString()));
	}

	JsonNode statusOf(Reserved r) throws Exception {
		return body(post("/api/v1/reservations/" + r.reference() + "/manual-payment/status", Map.of("phone", r.phone()), null, null).andExpect(status().isOk()).andReturn());
	}

	JsonNode paymentOf(Reserved r) throws Exception {
		return statusOf(r).get("payment");
	}

	static byte[] png(int seed) {
		var bytes = new byte[2000];
		new java.util.Random(seed).nextBytes(bytes);
		var header = new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A };
		System.arraycopy(header, 0, bytes, 0, header.length);
		return bytes;
	}

	static int counter = (int) (System.nanoTime() % 100_000);

	static synchronized byte[] uniquePng() {
		return png(++counter);
	}

	static final HttpClient HTTP = HttpClient.newHttpClient();

	ResultActions requestUpload(Reserved r, String contentType, Long size, String idempotencyKey, String phone) throws Exception {
		var body = new LinkedHashMap<String, Object>();
		body.put("contentType", contentType);
		body.put("sizeBytes", size);
		body.put("phone", phone);
		return post("/api/v1/reservations/" + r.reference() + "/manual-payment/receipt/uploads", body, null, idempotencyKey);
	}

	/** What the browser does with the presigned URL. */
	int putToStorage(JsonNode ticket, byte[] bytes) throws Exception {
		var target = ticket.get("upload");
		var request = HttpRequest.newBuilder(URI.create(target.get("url").asString())).PUT(HttpRequest.BodyPublishers.ofByteArray(bytes));
		target.get("headers").properties().forEach(e -> request.header(e.getKey(), e.getValue().asString()));
		return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
	}

	ResultActions complete(Reserved r, String uploadId, String phone) throws Exception {
		var body = new LinkedHashMap<String, Object>();
		body.put("phone", phone);
		return post("/api/v1/reservations/" + r.reference() + "/manual-payment/receipt/uploads/" + uploadId + "/complete", body, null, null);
	}

	/** The three steps as the browser performs them. Returns the completion, or the ticket if that was already refused. */
	ResultActions upload(Reserved r, byte[] bytes, String contentType, String idempotencyKey, String phone) throws Exception {
		var requested = requestUpload(r, contentType, (long) bytes.length, idempotencyKey, phone);
		if (requested.andReturn().getResponse().getStatus() != 201) {
			return requested;
		}
		var ticket = body(requested.andReturn());
		if (!ticket.get("upload").isNull()) {
			assertThat(putToStorage(ticket, bytes)).isEqualTo(200);
		}
		return complete(r, ticket.get("uploadId").asString(), phone);
	}

	ResultActions downloadUrl(Reserved r, String receiptId, String phone) throws Exception {
		return post("/api/v1/reservations/" + r.reference() + "/manual-payment/receipts/" + receiptId + "/download-url", Map.of("phone", phone), null, null);
	}

	HttpResponse<byte[]> fetch(String url) throws Exception {
		return HTTP.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
	}

	JsonNode submitReceipt(Reserved r) throws Exception {
		return body(upload(r, uniquePng(), "image/png", key(), r.phone()).andExpect(status().isCreated()).andReturn()).get("payment");
	}

	UUID paymentId(Reserved r) {
		return manualPayments.findByReservation(r.id()).orElseThrow().id();
	}

	String admin(Reserved r) {
		return "/api/v1/admin/manual-payments/" + paymentId(r);
	}

	ResultActions decide(Reserved r, String action, Object body, String bearer) throws Exception {
		return post(admin(r) + "/" + action, body, bearer, key());
	}

	ResultActions confirm(Reserved r, String bearer) throws Exception {
		return decide(r, "confirm", Map.of("amount", "25000.00", "currency", "HTG"), bearer);
	}

	List<NotificationType> customerMessages(Reserved r) {
		return notifications.list(new NotificationQuery(null, null, r.id()), new PageRequest(0, 100)).items().stream().map(n -> n.type()).sorted().toList();
	}

	int alerts(String bearer, String reference, String type) throws Exception {
		var page = body(get("/api/v1/admin/alerts?onlyOpen=false&size=100", bearer).andExpect(status().isOk()).andReturn());
		int count = 0;
		for (var a : page.get("items")) {
			if (reference.equals(a.get("reference").asString()) && type.equals(a.get("type").asString())) {
				count++;
			}
		}
		return count;
	}

	// ---- configuration ------------------------------------------------------------------------------------------

	@Test
	void theOwnerConfiguresEachMethodIndependently_numbersAreNormalized_andTheyCanBeDisabledAndCleared() throws Exception {
		clear("MONCASH");
		clear("NATCASH");
		var none = settings();
		assertThat(none.get("receiptStorageConfigured").asBoolean()).isTrue();
		for (var m : none.get("methods")) {
			assertThat(m.get("available").asBoolean()).isFalse();
			assertThat(m.get("phone").isNull()).isTrue();
		}

		// only MonCash: NatCash stays unavailable
		putMethod("MONCASH", new LinkedHashMap<>(Map.of("phone", "(509) 3712-3456", "enabled", true, "version", versionOf("MONCASH"))), owner).andExpect(status().isOk())
				.andExpect(jsonPath("$.phone").value("+50937123456")).andExpect(jsonPath("$.available").value(true));
		assertThat(options().get("manualMethods")).extracting(JsonNode::asString).containsExactly("MONCASH");

		// the other one independently
		putMethod("NATCASH", new LinkedHashMap<>(Map.of("phone", "4412 3456", "enabled", true, "version", versionOf("NATCASH"))), owner).andExpect(status().isOk())
				.andExpect(jsonPath("$.phone").value("+50944123456"));
		assertThat(options().get("manualMethods")).extracting(JsonNode::asString).containsExactly("MONCASH", "NATCASH");

		// disable MonCash: the number is kept, the method disappears
		putMethod("MONCASH", new LinkedHashMap<>(Map.of("enabled", false, "version", versionOf("MONCASH"))), owner).andExpect(status().isOk())
				.andExpect(jsonPath("$.phone").value("+50937123456")).andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.available").value(false));
		assertThat(options().get("manualMethods")).extracting(JsonNode::asString).containsExactly("NATCASH");

		// change the number later, then clear it
		putMethod("NATCASH", new LinkedHashMap<>(Map.of("phone", "+509 4499 9999", "enabled", true, "version", versionOf("NATCASH"))), owner).andExpect(jsonPath("$.phone").value("+50944999999"));
		clear("NATCASH");
		assertThat(options().get("manualMethods")).isEmpty();
		assertThat(settings().get("methods").get(1).get("phone").isNull()).isTrue();
	}

	@Test
	void anInvalidOrMissingNumberCannotBeEnabled_andTheMessagesNameTheField() throws Exception {
		clear("MONCASH");
		clear("NATCASH");
		for (var bad : List.of("+1 809 555 1234", "+509 123", "3712345", "+33 6 12 34 56 78", "abc", "+509 0712 3456")) {
			putMethod("MONCASH", new LinkedHashMap<>(Map.of("phone", bad, "enabled", true, "version", versionOf("MONCASH"))), owner).andExpect(status().isUnprocessableContent())
					.andExpect(jsonPath("$.errors[0].field").value("phone")).andExpect(jsonPath("$.errors[0].code").value("invalid"));
		}
		putMethod("MONCASH", new LinkedHashMap<>(Map.of("enabled", true, "version", versionOf("MONCASH"))), owner).andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.errors[0].field").value("phone")).andExpect(jsonPath("$.errors[0].code").value("required"));
		// even disabling cannot store garbage
		putMethod("MONCASH", new LinkedHashMap<>(Map.of("phone", "12", "enabled", false, "version", versionOf("MONCASH"))), owner).andExpect(status().isUnprocessableContent());
		assertThat(options().get("manualMethods")).isEmpty();
		// an unknown or non-manual method is not configurable here
		putMethod("STRIPE_CHECKOUT", Map.of("enabled", true), owner).andExpect(status().isUnprocessableContent());
		putMethod("CASH_AT_PICKUP", Map.of("enabled", true), owner).andExpect(status().isUnprocessableContent());
	}

	@Test
	void settingsAreOwnerOnly_andAConcurrentEditIsDetected() throws Exception {
		var version = versionOf("MONCASH");
		for (var token : List.of(manager, counterStaff)) {
			putMethod("MONCASH", Map.of("phone", "3712 3456", "enabled", true, "version", version), token).andExpect(status().isForbidden());
			get("/api/v1/admin/settings/payment-methods", token).andExpect(status().isForbidden());
		}
		put("/api/v1/admin/settings/payment-methods/MONCASH", Map.of("enabled", true), null).andExpect(status().isUnauthorized());
		putMethod("MONCASH", Map.of("phone", "3712 3456", "enabled", true, "version", version), owner).andExpect(status().isOk());
		putMethod("MONCASH", Map.of("phone", "3712 9999", "enabled", true, "version", version), owner).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("concurrent_update"));
	}

	@Test
	void thePublicOptionsListMethodNamesNeverANumber() throws Exception {
		var result = get("/api/v1/store/payment-options", null).andExpect(status().isOk()).andReturn();
		var text = result.getResponse().getContentAsString();
		assertThat(text).doesNotContain("509").doesNotContain("3712").doesNotContain("4412");
		assertThat(body(result).get("manualMethods")).extracting(JsonNode::asString).containsExactly("MONCASH", "NATCASH");
	}

	JsonNode options() throws Exception {
		return body(get("/api/v1/store/payment-options", null).andExpect(status().isOk()).andReturn());
	}

	// ---- selection and availability (the backend decides, not the frontend) -----------------------------------------------

	@Test
	void aMethodThatIsNotAvailableCannotBeSelected_andNothingIsHeld() throws Exception {
		clear("NATCASH");
		int reservedBefore = inventory.positionsOf(List.of(mattress.id())).get(mattress.id()).getFirst().reserved();
		var request = request(freshPhone(), line(mattress, 1, "HTG"));
		request.put("paymentMethod", "NATCASH");
		post("/api/v1/reservations", request, null, key()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("payment_method_unavailable"));
		// a disabled one is just as unavailable
		putMethod("MONCASH", new LinkedHashMap<>(Map.of("enabled", false, "version", versionOf("MONCASH"))), owner).andExpect(status().isOk());
		request.put("paymentMethod", "MONCASH");
		post("/api/v1/reservations", request, null, key()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("payment_method_unavailable"));
		assertThat(inventory.positionsOf(List.of(mattress.id())).get(mattress.id()).getFirst().reserved()).isEqualTo(reservedBefore);
		// methods the customer may never choose at checkout
		for (var wrong : List.of("STRIPE_CHECKOUT", "CASH_AT_PICKUP", "BITCOIN", "moncash ")) {
			request.put("paymentMethod", wrong);
			var result = post("/api/v1/reservations", request, null, key()).andReturn();
			if (!wrong.equals("moncash ")) {
				assertThat(result.getResponse().getStatus()).as(wrong).isEqualTo(422);
			}
		}
	}

	@Test
	void reservationOnlyStillWorksWithAndWithoutPaymentMethodsConfigured() throws Exception {
		var plain = reserve(null);
		assertThat(plain.view().get("manualPayment").isNull()).isTrue();
		assertThat(statusOf(plain).get("payment").isNull()).isTrue();
		assertThat(customerMessages(plain)).containsExactly(NotificationType.RESERVATION_SUBMITTED);

		var later = reserve("PAY_LATER");
		assertThat(later.view().get("manualPayment").isNull()).isTrue();
		assertThat(customerMessages(later)).containsExactly(NotificationType.RESERVATION_SUBMITTED);

		clear("MONCASH");
		clear("NATCASH");
		var none = reserve(null);
		assertThat(none.view().get("status").asString()).isEqualTo("PENDING_REVIEW");
		assertThat(none.view().get("paymentStatus").asString()).isEqualTo("UNPAID");
		assertThat(options().get("manualMethods")).isEmpty();
		// staff still lifecycle it as before, and cash at pickup is unchanged
		reservations.accept(none.id(), staff, null);
		reservations.markReady(none.id(), staff, null, null);
		post("/api/v1/admin/reservations/" + none.id() + "/payments", Map.of("amount", "25000.00", "currency", "HTG", "method", "CASH_AT_PICKUP"), owner, key()).andExpect(status().isCreated());
		reservations.collect(none.id(), staff, null);
		assertThat(reservations.get(none.id()).status().name()).isEqualTo("COLLECTED");
	}

	// ---- instructions -------------------------------------------------------------------------------------------

	@Test
	void choosingMonCashIssuesInstructionsWithTheExactAmountAndTheNumberShownAtThatMoment() throws Exception {
		var r = reserve("MONCASH");
		assertThat(r.view().get("manualPayment").get("method").asString()).isEqualTo("MONCASH");
		assertThat(r.view().get("manualPayment").get("status").asString()).isEqualTo("AWAITING_PAYMENT");
		var p = paymentOf(r);
		assertThat(p.get("method").asString()).isEqualTo("MONCASH");
		assertThat(p.get("status").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(p.get("amount").asString()).isEqualTo("25000.00");
		assertThat(p.get("currency").asString()).isEqualTo("HTG");          // the reservation's own currency, never converted
		assertThat(p.get("recipientPhone").asString()).isEqualTo("+50937123456");
		assertThat(p.get("canSubmitReceipt").asBoolean()).isTrue();
		assertThat(p.get("receipts")).isEmpty();
		assertThat(customerMessages(r)).containsExactlyInAnyOrder(NotificationType.RESERVATION_SUBMITTED, NotificationType.MANUAL_PAYMENT_INSTRUCTIONS);
		assertThat(alerts(manager, r.reference(), "PAYMENT_REQUIRED")).isEqualTo(1);
		assertThat(alerts(manager, r.reference(), "RESERVATION_NEW")).isEqualTo(1);
		// the amount can only come from the reservation: a lying client field changes nothing
		var lying = request(freshPhone(), line(mattress, 1, "HTG"));
		lying.put("paymentMethod", "NATCASH");
		lying.put("paymentAmount", "1.00");
		var other = body(post("/api/v1/reservations", lying, null, key()).andExpect(status().isCreated()).andReturn());
		assertThat(other.get("manualPayment").get("amount").asString()).isEqualTo("25000.00");
	}

	@Test
	void aUsdReservationKeepsItsOwnCurrencyAndAmountWithoutAnyConversion() throws Exception {
		var phone = freshPhone();
		var request = request(phone, line(mattress, 1, "USD"));
		request.put("paymentMethod", "NATCASH");
		var view = reserve(request, null);
		var p = body(post("/api/v1/reservations/" + view.get("reference").asString() + "/manual-payment/status", Map.of("phone", phone), null, null).andReturn()).get("payment");
		assertThat(p.get("amount").asString()).isEqualTo("180.00");
		assertThat(p.get("currency").asString()).isEqualTo("USD");
		assertThat(p.get("method").asString()).isEqualTo("NATCASH");
	}

	@Test
	void changingTheConfigurationLaterNeverChangesTheNumberAnExistingPaymentWasShown() throws Exception {
		var before = reserve("MONCASH");
		putMethod("MONCASH", new LinkedHashMap<>(Map.of("phone", "+509 3799 0000", "enabled", true, "version", versionOf("MONCASH"))), owner).andExpect(status().isOk());
		var after = reserve("MONCASH");
		assertThat(paymentOf(before).get("recipientPhone").asString()).isEqualTo("+50937123456");
		assertThat(paymentOf(after).get("recipientPhone").asString()).isEqualTo("+50937990000");
		// even clearing the configuration does not move or break a pending payment: the customer can still send the receipt, and staff see the number that was shown
		clear("MONCASH");
		assertThat(paymentOf(before).get("recipientPhone").asString()).isEqualTo("+50937123456");
		submitReceipt(before);
		get(admin(before), manager).andExpect(status().isOk()).andExpect(jsonPath("$.recipientPhone").value("+50937123456"));
	}

	// ---- receipts -----------------------------------------------------------------------------------------------

	@Test
	void receiptsAreValidated_andAFailedUploadChangesNothing() throws Exception {
		var r = reserve("MONCASH");
		upload(r, "not an image".getBytes(), "text/plain", key(), r.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].field").value("file"))
				.andExpect(jsonPath("$.errors[0].code").value("unsupported_type"));
		upload(r, "<html><script>alert(1)</script></html>".getBytes(), "image/png", key(), r.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].code").value("content_mismatch"));
		upload(r, new byte[0], "image/png", key(), r.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].code").value("required"));
		var tooBig = new byte[MAX_RECEIPT + 1];
		System.arraycopy(png(1), 0, tooBig, 0, 100);
		upload(r, tooBig, "image/png", key(), r.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].code").value("too_large"));
		upload(r, uniquePng(), "image/png", null, r.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("idempotency_key_required"));
		requestUpload(r, null, null, key(), r.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].field").value("file"));   // no file
		var p = paymentOf(r);
		assertThat(p.get("status").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(p.get("receipts")).isEmpty();
		assertThat(receiptRows.findByManualPaymentIdOrderBySequenceAsc(paymentId(r))).isEmpty();
	}

	@Test
	void submittingAReceiptMovesToAwaitingReviewNotToConfirmed_storesItPrivately_andNeverExposesTheStoragePath() throws Exception {
		var r = reserve("MONCASH");
		var bytes = uniquePng();
		var result = upload(r, bytes, "image/png", key(), r.phone()).andExpect(status().isCreated()).andReturn();
		var text = result.getResponse().getContentAsString();
		var p = body(result).get("payment");
		assertThat(p.get("status").asString()).isEqualTo("RECEIPT_SUBMITTED");
		assertThat(p.get("canSubmitReceipt").asBoolean()).isFalse();
		assertThat(p.get("receipts")).hasSize(1);
		assertThat(text).doesNotContain("payment-receipts/").doesNotContain("storage").doesNotContain(RECEIPTS);
		// not confirmed, not paid, reservation untouched
		var view = body(post("/api/v1/reservations/lookup", Map.of("reference", r.reference(), "phone", r.phone()), null, null).andReturn());
		assertThat(view.get("paymentStatus").asString()).isEqualTo("UNPAID");
		assertThat(view.get("status").asString()).isEqualTo("PENDING_REVIEW");
		assertThat(ledger.payments(r.id())).isEmpty();

		// the object is in the PRIVATE bucket: stored, but an anonymous request to the S3 endpoint is refused
		var row = receiptRows.findByManualPaymentIdOrderBySequenceAsc(paymentId(r)).getFirst();
		assertThat(row.storageKey).startsWith("payment-receipts/" + r.id() + "/");
		var anonymous = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(MinioSupport.endpoint() + "/" + RECEIPTS + "/" + row.storageKey)).GET().build(), HttpResponse.BodyHandlers.discarding());
		assertThat(anonymous.statusCode()).isIn(401, 403);
		var viaImageBucket = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(MinioSupport.endpoint() + "/" + IMAGES + "/" + row.storageKey)).GET().build(), HttpResponse.BodyHandlers.discarding());
		assertThat(viaImageBucket.statusCode()).isIn(401, 403, 404);

		assertThat(customerMessages(r)).contains(NotificationType.MANUAL_PAYMENT_RECEIPT_SUBMITTED);
		assertThat(alerts(manager, r.reference(), "RECEIPT_SUBMITTED")).isEqualTo(1);
		// a retry of the same request (same key) changes nothing
		var key = key();
		var second = reserve("NATCASH");
		var again = uniquePng();
		upload(second, again, "image/png", key, second.phone()).andExpect(status().isCreated());
		upload(second, again, "image/png", key, second.phone()).andExpect(status().isCreated());
		assertThat(receiptRows.findByManualPaymentIdOrderBySequenceAsc(paymentId(second))).hasSize(1);
		assertThat(customerMessages(second).stream().filter(t -> t == NotificationType.MANUAL_PAYMENT_RECEIPT_SUBMITTED).count()).isEqualTo(1);
	}

	@Test
	void theSameFileCannotBeSubmittedTwiceForOnePayment_andTheNumberOfReceiptsIsBounded() throws Exception {
		var r = reserve("MONCASH");
		var bytes = uniquePng();
		upload(r, bytes, "image/png", key(), r.phone()).andExpect(status().isCreated());
		decide(r, "request-resubmission", Map.of("reason", "Photo trop sombre"), manager).andExpect(status().isOk());
		upload(r, bytes, "image/png", key(), r.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("receipt_duplicate"));
		for (int i = 2; i <= 5; i++) {
			upload(r, uniquePng(), "image/png", key(), r.phone()).andExpect(status().isCreated());
			decide(r, "request-resubmission", Map.of("reason", "Encore un essai " + i), manager).andExpect(status().isOk());
		}
		upload(r, uniquePng(), "image/png", key(), r.phone()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("receipt_limit_reached"));
	}

	@Test
	void aCustomerCannotSubmitOrReadAnotherCustomersReceipt() throws Exception {
		var mine = reserve("MONCASH");
		var theirs = reserve("MONCASH");
		var receipt = submitReceipt(theirs).get("receipts").get(0).get("id").asString();
		// wrong phone, someone else's reference with my phone, no proof at all: the same 404
		upload(theirs, uniquePng(), "image/png", key(), mine.phone()).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("reservation_not_found"));
		upload(theirs, uniquePng(), "image/png", key(), "37000000").andExpect(status().isNotFound());
		upload(theirs, uniquePng(), "image/png", key(), null).andExpect(status().isUnprocessableContent());
		var ownReceipt = downloadUrl(theirs, receipt, theirs.phone()).andExpect(status().isOk())
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
				.andExpect(jsonPath("$.contentType").value("image/png"));
		var link = body(ownReceipt.andReturn());
		assertThat(java.time.Instant.parse(link.get("expiresAt").asString())).isBefore(java.time.Instant.now().plusSeconds(90));   // short-lived
		var file = fetch(link.get("url").asString());
		assertThat(file.statusCode()).isEqualTo(200);
		assertThat(file.headers().firstValue("Content-Type")).contains("image/png");
		assertThat(file.headers().firstValue("Cache-Control")).contains("no-store");
		assertThat(fetch(link.get("url").asString().replaceAll("\\?.*", "")).statusCode()).as("without the signature the object is private").isIn(401, 403);
		downloadUrl(theirs, receipt, mine.phone()).andExpect(status().isNotFound());
		downloadUrl(mine, receipt, mine.phone()).andExpect(status().isNotFound());   // their receipt id under MY reservation
		downloadUrl(theirs, receipt, "37000000").andExpect(status().isNotFound());
		post("/api/v1/reservations/" + theirs.reference() + "/manual-payment/status", Map.of("phone", mine.phone()), null, null).andExpect(status().isNotFound());
		// a signed-in customer who is not the owner and gives no phone is refused too
		post("/api/v1/reservations/" + theirs.reference() + "/manual-payment/status", Map.of(), token(UUID.randomUUID()), null).andExpect(status().isNotFound());
	}

	@Test
	void staffOpenReceiptsAndEveryOpeningIsRecorded_counterStaffAndCustomersCannot() throws Exception {
		var r = reserve("MONCASH");
		var receiptId = submitReceipt(r).get("receipts").get(0).get("id").asString();
		var url = admin(r) + "/receipts/" + receiptId + "/download-url";
		var link = body(post(url, Map.of(), manager, null).andExpect(status().isOk()).andExpect(jsonPath("$.contentType").value("image/png"))
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store"))).andReturn());
		var file = fetch(link.get("url").asString());
		assertThat(file.statusCode()).isEqualTo(200);
		assertThat(file.headers().firstValue("Content-Type")).contains("image/png");
		var stored = receiptRows.findByManualPaymentIdOrderBySequenceAsc(paymentId(r)).getFirst();
		assertThat((long) file.body().length).isEqualTo(stored.sizeBytes);
		post(admin(r) + "/receipts/current/download-url", Map.of(), owner, null).andExpect(status().isOk());
		post(url, Map.of(), counterStaff, null).andExpect(status().isForbidden());
		post(url, Map.of(), token(UUID.randomUUID()), null).andExpect(status().isForbidden());   // a signed-in customer
		post(url, Map.of(), null, null).andExpect(status().isUnauthorized());
		var detail = body(get(admin(r), manager).andReturn());
		var opened = 0;
		for (var e : detail.get("history")) {
			if (e.get("type").asString().equals("RECEIPT_VIEWED")) {
				opened++;
				assertThat(e.get("actorUserId").asString()).isNotBlank();
			}
		}
		assertThat(opened).isEqualTo(2);
		// the customer's own view of the history does not show staff reads
		assertThat(paymentOf(r).get("history").toString()).doesNotContain("RECEIPT_VIEWED");
	}

	// ---- the direct upload --------------------------------------------------------------------------------------

	@Test
	void usingTheUploadUrlAgainCannotChangeAnAcceptedReceipt_andACompletedUploadCannotBeReplayed() throws Exception {
		var r = reserve("MONCASH");
		var bytes = uniquePng();
		var ticket = body(requestUpload(r, "image/png", (long) bytes.length, key(), r.phone()).andExpect(status().isCreated()).andReturn());
		var target = URI.create(ticket.get("upload").get("url").asString());
		assertThat(target.getPath()).startsWith("/" + RECEIPTS + "/receipt-uploads/" + r.id() + "/");   // no uploads bucket configured here: the private receipts bucket
		assertThat(paymentOf(r).get("status").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(putToStorage(ticket, bytes)).isEqualTo(200);
		assertThat(fetch(target.getScheme() + "://" + target.getRawAuthority() + target.getRawPath()).statusCode()).as("the temporary object is private").isIn(401, 403);
		var uploadId = ticket.get("uploadId").asString();
		complete(r, uploadId, r.phone()).andExpect(status().isCreated());
		var row = receiptRows.findByManualPaymentIdOrderBySequenceAsc(paymentId(r)).getFirst();
		assertThat(target.getPath()).doesNotContain(row.storageKey);

		assertThat(putToStorage(ticket, uniquePng())).as("the URL is still valid until it expires").isEqualTo(200);
		var link = body(downloadUrl(r, row.getId().toString(), r.phone()).andExpect(status().isOk()).andReturn());
		assertThat(fetch(link.get("url").asString()).body()).isEqualTo(bytes);

		// completing again changes nothing, even once another receipt is wanted
		decide(r, "request-resubmission", Map.of("reason", "Photo trop sombre"), manager).andExpect(status().isOk());
		complete(r, uploadId, r.phone()).andExpect(status().isCreated()).andExpect(jsonPath("$.payment.status").value("RESUBMISSION_REQUIRED"));
		assertThat(receiptRows.findByManualPaymentIdOrderBySequenceAsc(paymentId(r))).hasSize(1);
	}

	@Test
	void anUploadBelongsToOneReservation_isCompletedOnlyWithWhatWasAuthorized_andARejectedOneIsSpent() throws Exception {
		var mine = reserve("MONCASH");
		var theirs = reserve("MONCASH");
		var bytes = uniquePng();
		var ticket = body(requestUpload(theirs, "image/png", (long) bytes.length, key(), theirs.phone()).andReturn());
		var uploadId = ticket.get("uploadId").asString();
		complete(theirs, uploadId, theirs.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("upload_missing"));
		assertThat(putToStorage(ticket, java.util.Arrays.copyOf(bytes, bytes.length - 1))).as("another size does not match the signature").isEqualTo(403);
		assertThat(putToStorage(ticket, bytes)).isEqualTo(200);                                          // a failed upload can be sent again
		complete(mine, uploadId, mine.phone()).andExpect(status().isNotFound());                         // their upload under MY reservation
		complete(theirs, uploadId, mine.phone()).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("reservation_not_found"));
		assertThat(paymentOf(theirs).get("receipts")).isEmpty();
		complete(theirs, uploadId, theirs.phone()).andExpect(status().isCreated());

		var html = "<html><script>alert(1)</script></html>".getBytes();
		var bad = body(requestUpload(mine, "image/png", (long) html.length, key(), mine.phone()).andReturn());
		assertThat(putToStorage(bad, html)).isEqualTo(200);
		complete(mine, bad.get("uploadId").asString(), mine.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].code").value("content_mismatch"));
		complete(mine, bad.get("uploadId").asString(), mine.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("upload_not_pending"));
		var path = URI.create(bad.get("upload").get("url").asString()).getPath().substring(("/" + RECEIPTS + "/").length());
		assertThat(MinioSupport.storage(RECEIPTS).inspect(path, 1)).as("the rejected temporary object was deleted").isEmpty();
		assertThat(paymentOf(mine).get("status").asString()).isEqualTo("AWAITING_PAYMENT");
	}

	static byte[] webp() {
		var bytes = new byte[400];
		System.arraycopy(new byte[] { 'R', 'I', 'F', 'F', 1, 0, 0, 0, 'W', 'E', 'B', 'P' }, 0, bytes, 0, 12);
		return bytes;
	}

	@Test
	void webpReceiptsAreRefused_includingOnesRenamedToAnAcceptedType() throws Exception {
		var r = reserve("MONCASH");
		upload(r, webp(), "image/webp", key(), r.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].code").value("unsupported_type"));
		var bytes = webp();
		var ticket = body(requestUpload(r, "image/png", (long) bytes.length, key(), r.phone()).andExpect(status().isCreated()).andReturn());   // the claim passes; the content decides
		assertThat(putToStorage(ticket, bytes)).isEqualTo(200);
		var uploadId = ticket.get("uploadId").asString();
		complete(r, uploadId, r.phone()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].field").value("file")).andExpect(jsonPath("$.errors[0].code").value("unsupported_type"));
		complete(r, uploadId, r.phone()).andExpect(jsonPath("$.code").value("upload_not_pending"));
		var temporary = URI.create(ticket.get("upload").get("url").asString()).getPath().substring(("/" + RECEIPTS + "/").length());
		assertThat(MinioSupport.storage(RECEIPTS).inspect(temporary, 1)).isEmpty();
		assertThat(paymentOf(r).get("status").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(receiptRows.findByManualPaymentIdOrderBySequenceAsc(paymentId(r))).isEmpty();
	}

	@Test
	void aWebpReceiptStoredBeforeTheRuleCanStillBeReadByItsOwnerAndStaff() throws Exception {
		var r = reserve("MONCASH");
		var bytes = webp();
		var payment = manualPayments.findByReservation(r.id()).orElseThrow();
		var id = UUID.randomUUID();
		var storageKey = "payment-receipts/" + r.id() + "/" + payment.id() + "/" + id + ".webp";
		receiptStorage.put(storageKey, bytes, "image/webp");
		manualPayments.insertReceipt(new com.anadepot.core.payment.model.ManualPaymentReceipt(id, payment.id(), 1, storageKey, "image/webp", bytes.length, "0".repeat(64), java.time.Instant.now(), com.anadepot.core.shared.Actor.guest()));

		var mine = body(downloadUrl(r, id.toString(), r.phone()).andExpect(status().isOk()).andExpect(jsonPath("$.contentType").value("image/webp")).andReturn());
		assertThat(fetch(mine.get("url").asString()).body()).isEqualTo(bytes);
		post(admin(r) + "/receipts/" + id + "/download-url", Map.of(), manager, null).andExpect(status().isOk());
		downloadUrl(r, id.toString(), "37000000").andExpect(status().isNotFound());
	}

	// ---- verification -------------------------------------------------------------------------------------------

	@Test
	void confirmingIsAnExplicitStaffActionThatPostsTheMoneyToTheLedgerOnceAndKeepsTheReservationLifecycle() throws Exception {
		var r = reserve("MONCASH");
		var reservedBefore = inventory.positionsOf(List.of(mattress.id())).get(mattress.id()).getFirst();
		assertThat(paymentOf(r).get("status").asString()).isEqualTo("AWAITING_PAYMENT");
		// nothing to confirm before a receipt exists
		confirm(r, manager).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("invalid_status"));
		submitReceipt(r);
		// the receipt alone changed nothing financial
		assertThat(ledger.payments(r.id())).isEmpty();
		decide(r, "start-review", Map.of(), manager).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UNDER_REVIEW"));
		decide(r, "start-review", Map.of(), manager).andExpect(status().isConflict());   // already taken
		// the amount must match exactly
		decide(r, "confirm", Map.of("amount", "24999.99", "currency", "HTG"), manager).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("amount_mismatch"));
		decide(r, "confirm", Map.of("amount", "25000.00", "currency", "USD"), manager).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("amount_mismatch"));
		decide(r, "confirm", Map.of("currency", "HTG"), manager).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].field").value("amount"));
		assertThat(ledger.payments(r.id())).isEmpty();

		var key = key();
		var body = Map.of("amount", "25000.00", "currency", "HTG");
		var result = post(admin(r) + "/confirm", body, manager, key).andExpect(status().isOk()).andReturn();
		var detail = body(result);
		assertThat(detail.get("status").asString()).isEqualTo("CONFIRMED");
		assertThat(detail.get("verifiedAmount").asString()).isEqualTo("25000.00");
		assertThat(detail.get("verifiedCurrency").asString()).isEqualTo("HTG");
		assertThat(detail.get("decidedBy").asString()).isEqualTo(managerId.toString());
		assertThat(detail.get("decidedAt").asString()).isNotBlank();
		assertThat(detail.get("reservationPaymentStatus").asString()).isEqualTo("PAID");
		assertThat(detail.get("balance").get("due").asString()).isEqualTo("0.00");

		// the ledger: exactly one MONCASH payment recorded by the verifying staff member
		var posted = ledger.payments(r.id());
		assertThat(posted).hasSize(1);
		assertThat(posted.getFirst().method()).isEqualTo(PaymentMethod.MONCASH);
		assertThat(posted.getFirst().amount().amount()).isEqualByComparingTo("25000.00");
		assertThat(posted.getFirst().recordedBy()).isEqualTo(managerId);
		assertThat(ledger.ledger(r.id())).hasSize(1);
		assertThat(payments.reconcile(r.id()).consistent()).isTrue();

		// the same request again (a retry) returns the same result and posts nothing more; a NEW attempt is a conflict
		post(admin(r) + "/confirm", body, manager, key).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONFIRMED"));
		post(admin(r) + "/confirm", body, owner, key()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("invalid_status"));
		decide(r, "reject", Map.of("reason", "trop tard"), owner).andExpect(status().isConflict());
		assertThat(ledger.payments(r.id())).hasSize(1);

		// the verified payment is a financial fact: it cannot be reversed as if it were counter cash (a correction is a ledger adjustment)
		post("/api/v1/admin/payments/" + posted.getFirst().id() + "/reversal", Map.of("reason", "erreur"), owner, key()).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("online_payment_reversal_unsupported"));
		assertThat(ledger.ledger(r.id())).hasSize(1);

		// the reservation is NOT moved by a payment confirmation, stock is untouched, and the customer is told once
		var reservation = reservations.get(r.id());
		assertThat(reservation.status().name()).isEqualTo("PENDING_REVIEW");
		var reservedAfter = inventory.positionsOf(List.of(mattress.id())).get(mattress.id()).getFirst();
		assertThat(reservedAfter.reserved()).isEqualTo(reservedBefore.reserved());
		assertThat(reservedAfter.onHand()).isEqualTo(reservedBefore.onHand());
		assertThat(customerMessages(r).stream().filter(t -> t == NotificationType.PAYMENT_RECEIVED).count()).isEqualTo(1);
		assertThat(paymentOf(r).get("status").asString()).isEqualTo("CONFIRMED");

		// the existing pickup workflow continues: accept, mark ready, collect (already paid)
		reservations.accept(r.id(), staff, null);
		reservations.markReady(r.id(), staff, null, null);
		post("/api/v1/admin/reservations/" + r.id() + "/payments", Map.of("amount", "25000.00", "currency", "HTG", "method", "CASH_AT_PICKUP"), owner, key()).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("already_paid"));
		reservations.collect(r.id(), staff, null);
		assertThat(reservations.get(r.id()).status().name()).isEqualTo("COLLECTED");
		assertThat(inventory.positionsOf(List.of(mattress.id())).get(mattress.id()).getFirst().onHand()).isEqualTo(reservedBefore.onHand() - 1);   // deducted once, at collection
	}

	@Test
	void aRejectionNeedsAReason_isShownToTheCustomer_andAllowsACorrectedReceiptThatIsThenConfirmed() throws Exception {
		var r = reserve("MONCASH");
		var first = submitReceipt(r);
		decide(r, "reject", Map.of("reason", "  "), manager).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].field").value("reason"));
		decide(r, "reject", Map.of("allowResubmission", true), manager).andExpect(status().isUnprocessableContent());
		decide(r, "reject", Map.of("reason", "Le montant du reçu est de 20 000 HTG.", "allowResubmission", true), manager).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
		var p = paymentOf(r);
		assertThat(p.get("status").asString()).isEqualTo("REJECTED");
		assertThat(p.get("reason").asString()).isEqualTo("Le montant du reçu est de 20 000 HTG.");
		assertThat(p.get("canSubmitReceipt").asBoolean()).isTrue();
		assertThat(ledger.payments(r.id())).isEmpty();
		assertThat(reservations.get(r.id()).status().name()).isEqualTo("PENDING_REVIEW");   // a rejected payment never cancels the reservation
		assertThat(customerMessages(r)).contains(NotificationType.MANUAL_PAYMENT_REJECTED);
		var rejected = notifications.list(new NotificationQuery(null, null, r.id()), new PageRequest(0, 100)).items().stream().filter(n -> n.type() == NotificationType.MANUAL_PAYMENT_REJECTED).toList();
		assertThat(rejected).hasSize(1);

		// a rejected payment cannot be confirmed; the customer replaces the receipt
		confirm(r, manager).andExpect(status().isConflict());
		var second = submitReceipt(r);
		assertThat(second.get("status").asString()).isEqualTo("RECEIPT_SUBMITTED");
		assertThat(second.get("receipts")).hasSize(2);
		assertThat(second.get("reason").isNull()).isTrue();
		assertThat(alerts(manager, r.reference(), "RECEIPT_RESUBMITTED")).isEqualTo(1);
		assertThat(alerts(manager, r.reference(), "RECEIPT_SUBMITTED")).isEqualTo(1);
		confirm(r, manager).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONFIRMED"));
		var history = body(get(admin(r), manager).andReturn()).get("history");
		var types = new ArrayList<String>();
		history.forEach(e -> types.add(e.get("type").asString()));
		assertThat(types).containsSubsequence("INSTRUCTIONS_ISSUED", "RECEIPT_SUBMITTED", "REJECTED", "RECEIPT_SUBMITTED", "CONFIRMED");
		assertThat(first.get("receipts").get(0).get("id").asString()).isNotEqualTo(second.get("receipts").get(1).get("id").asString());
	}

	@Test
	void aFinalRejectionClosesTheDoorToMoreReceipts() throws Exception {
		var r = reserve("NATCASH");
		submitReceipt(r);
		decide(r, "reject", Map.of("reason", "Ce reçu est falsifié.", "allowResubmission", false), manager).andExpect(status().isOk());
		var p = paymentOf(r);
		assertThat(p.get("canSubmitReceipt").asBoolean()).isFalse();
		assertThat(p.get("resubmissionAllowed").asBoolean()).isFalse();
		upload(r, uniquePng(), "image/png", key(), r.phone()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("invalid_status"));
		// the reservation itself is untouched and can still be paid at pickup
		assertThat(reservations.get(r.id()).status().name()).isEqualTo("PENDING_REVIEW");
	}

	@Test
	void aCorrectedReceiptCanBeRequested_andTheCustomerIsToldWhy() throws Exception {
		var r = reserve("MONCASH");
		submitReceipt(r);
		decide(r, "start-review", Map.of(), manager).andExpect(status().isOk());
		decide(r, "request-resubmission", Map.of("reason", ""), manager).andExpect(status().isUnprocessableContent());
		decide(r, "request-resubmission", Map.of("reason", "La photo est coupée."), manager).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RESUBMISSION_REQUIRED"));
		var p = paymentOf(r);
		assertThat(p.get("status").asString()).isEqualTo("RESUBMISSION_REQUIRED");
		assertThat(p.get("reason").asString()).isEqualTo("La photo est coupée.");
		assertThat(p.get("canSubmitReceipt").asBoolean()).isTrue();
		assertThat(customerMessages(r)).contains(NotificationType.MANUAL_PAYMENT_UNDER_REVIEW, NotificationType.MANUAL_PAYMENT_RESUBMISSION_REQUESTED);
		submitReceipt(r);
		confirm(r, owner).andExpect(status().isOk());
	}

	@Test
	void onlyOwnerAndManagerCanVerify_customersAndCounterStaffCannotConfirmAnything() throws Exception {
		var r = reserve("MONCASH");
		submitReceipt(r);
		var customer = token(UUID.randomUUID());
		for (var action : List.of("start-review", "confirm", "reject", "request-resubmission")) {
			var body = Map.of("amount", "25000.00", "currency", "HTG", "reason", "x");
			post(admin(r) + "/" + action, body, null, key()).andExpect(status().isUnauthorized());
			post(admin(r) + "/" + action, body, customer, key()).andExpect(status().isForbidden());     // a customer cannot confirm their own payment
			post(admin(r) + "/" + action, body, counterStaff, key()).andExpect(status().isForbidden());
		}
		get("/api/v1/admin/manual-payments", counterStaff).andExpect(status().isForbidden());
		get("/api/v1/admin/manual-payments", customer).andExpect(status().isForbidden());
		assertThat(paymentOf(r).get("status").asString()).isEqualTo("RECEIPT_SUBMITTED");
		assertThat(ledger.payments(r.id())).isEmpty();
		// the customer-facing API has no way to confirm either
		post("/api/v1/reservations/" + r.reference() + "/manual-payment/confirm", Map.of("phone", r.phone()), null, key()).andExpect(status().isUnauthorized());
		decide(r, "confirm", Map.of("amount", "25000.00", "currency", "HTG"), manager).andExpect(status().isOk());
	}

	@Test
	void everyDecisionNeedsAnIdempotencyKey() throws Exception {
		var r = reserve("MONCASH");
		submitReceipt(r);
		post(admin(r) + "/confirm", Map.of("amount", "25000.00", "currency", "HTG"), manager, null).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("idempotency_key_required"));
		assertThat(paymentOf(r).get("status").asString()).isEqualTo("RECEIPT_SUBMITTED");
	}

	@Test
	void twoStaffMembersConfirmingAtTheSameTimeProduceExactlyOneLedgerPayment() throws Exception {
		var r = reserve("MONCASH");
		submitReceipt(r);
		var pool = Executors.newFixedThreadPool(8);
		try {
			var tasks = new ArrayList<Callable<Integer>>();
			for (int i = 0; i < 8; i++) {
				var token = i % 2 == 0 ? manager : owner;
				tasks.add(() -> confirm(r, token).andReturn().getResponse().getStatus());
			}
			var statuses = new ArrayList<Integer>();
			for (var f : pool.invokeAll(tasks)) {
				statuses.add(f.get());
			}
			assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(1);
			assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(7);
		} finally {
			pool.shutdownNow();
		}
		assertThat(ledger.payments(r.id())).hasSize(1);
		assertThat(ledger.ledger(r.id())).hasSize(1);
		assertThat(payments.reconcile(r.id()).consistent()).isTrue();
		assertThat(customerMessages(r).stream().filter(t -> t == NotificationType.PAYMENT_RECEIVED).count()).isEqualTo(1);
	}

	@Test
	void aReceiptAndADecisionRacingForTheSamePaymentNeverCorruptTheState() throws Exception {
		var r = reserve("MONCASH");
		submitReceipt(r);
		decide(r, "reject", Map.of("reason", "Illisible", "allowResubmission", true), manager).andExpect(status().isOk());
		var pool = Executors.newFixedThreadPool(6);
		try {
			var tasks = new ArrayList<Callable<Integer>>();
			for (int i = 0; i < 3; i++) {
				tasks.add(() -> upload(r, uniquePng(), "image/png", key(), r.phone()).andReturn().getResponse().getStatus());
			}
			for (int i = 0; i < 3; i++) {
				tasks.add(() -> confirm(r, manager).andReturn().getResponse().getStatus());
			}
			var statuses = new ArrayList<Integer>();
			for (var f : pool.invokeAll(tasks)) {
				statuses.add(f.get());
			}
			assertThat(statuses.stream().filter(s -> s == 201).count()).as("exactly one new receipt is accepted: the payment then waits for review").isEqualTo(1);
		} finally {
			pool.shutdownNow();
		}
		var rows = receiptRows.findByManualPaymentIdOrderBySequenceAsc(paymentId(r));
		assertThat(rows).hasSize(2);
		assertThat(paymentOf(r).get("status").asString()).isIn("RECEIPT_SUBMITTED", "CONFIRMED");
		assertThat(ledger.payments(r.id()).size()).isLessThanOrEqualTo(1);
	}

	// ---- when the reservation ends -----------------------------------------------------------------------------------

	@Test
	void aReservationThatEndsBeforeAnyReceiptClosesThePayment_andNoReceiptIsAccepted() throws Exception {
		var r = reserve("MONCASH");
		reservations.cancel(r.id(), staff, "stock error", null);
		var p = paymentOf(r);
		assertThat(p.get("status").asString()).isEqualTo("CANCELLED");
		assertThat(p.get("canSubmitReceipt").asBoolean()).isFalse();
		upload(r, uniquePng(), "image/png", key(), r.phone()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("reservation_closed"));
	}

	@Test
	void aReservationThatEndsWithAReceiptWaitingIsFlaggedForStaffWhoStillDecide() throws Exception {
		var r = reserve("MONCASH");
		submitReceipt(r);
		reservations.cancel(r.id(), staff, "stock error", null);
		var detail = body(get(admin(r), manager).andReturn());
		assertThat(detail.get("status").asString()).isEqualTo("RECEIPT_SUBMITTED");
		assertThat(detail.get("requiresAttention").asBoolean()).isTrue();
		assertThat(alerts(manager, r.reference(), "PAYMENT_NEEDS_ATTENTION")).isEqualTo(1);
		// the customer really paid: staff confirm, the money is on the ledger (and is theirs to reimburse outside the platform)
		confirm(r, manager).andExpect(status().isOk());
		assertThat(ledger.payments(r.id())).hasSize(1);
		assertThat(reservations.get(r.id()).status().name()).isEqualTo("CANCELLED");
	}

	@Test
	void aCustomerCancellationAlertsTheTeam() throws Exception {
		var r = reserve("MONCASH");
		post("/api/v1/reservations/cancel", Map.of("reference", r.reference(), "phone", r.phone(), "reason", "J'ai changé d'avis"), null, null).andExpect(status().isOk());
		assertThat(alerts(counterStaff, r.reference(), "RESERVATION_CANCELLED_BY_CUSTOMER")).isEqualTo(1);
		assertThat(paymentOf(r).get("status").asString()).isEqualTo("CANCELLED");
	}

	// ---- queue, filters, alerts ----------------------------------------------------------------------------------

	@Test
	void theReviewQueueFiltersByStatusAndMethodAndSearch() throws Exception {
		var moncash = reserve("MONCASH");
		var natcash = reserve("NATCASH");
		submitReceipt(moncash);
		submitReceipt(natcash);
		decide(natcash, "start-review", Map.of(), manager);
		String base = "/api/v1/admin/manual-payments?size=100";
		assertThat(refs(get(base + "&status=RECEIPT_SUBMITTED&method=MONCASH", manager))).contains(moncash.reference()).doesNotContain(natcash.reference());
		assertThat(refs(get(base + "&status=UNDER_REVIEW", manager))).contains(natcash.reference()).doesNotContain(moncash.reference());
		assertThat(refs(get(base + "&status=RECEIPT_SUBMITTED,UNDER_REVIEW", manager))).contains(moncash.reference(), natcash.reference());
		assertThat(refs(get(base + "&q=" + natcash.reference().substring(4, 10), manager))).contains(natcash.reference());
		get(base + "&status=NOPE", manager).andExpect(status().isUnprocessableContent());
		get(base + "&method=CASH_AT_PICKUP", manager).andExpect(status().isUnprocessableContent());
		var counter = body(get("/api/v1/admin/manual-payments/awaiting-count", manager).andExpect(status().isOk()).andReturn());
		assertThat(counter.get("awaitingDecision").asLong()).isGreaterThanOrEqualTo(2);
		var detail = body(get(admin(moncash), manager).andReturn());
		assertThat(detail.get("customer").get("firstName").asString()).isEqualTo("Marie");
		assertThat(detail.get("amount").asString()).isEqualTo("25000.00");
		assertThat(detail.get("currency").asString()).isEqualTo("HTG");
		assertThat(detail.get("method").asString()).isEqualTo("MONCASH");
		assertThat(detail.get("recipientPhone").asString()).isEqualTo("+50937123456");
	}

	List<String> refs(ResultActions actions) throws Exception {
		var refs = new ArrayList<String>();
		body(actions.andExpect(status().isOk()).andReturn()).get("items").forEach(i -> refs.add(i.get("reference").asString()));
		return refs;
	}

	@Test
	void teamAlertsAreFilteredByPermission_andCanBeAcknowledged() throws Exception {
		var r = reserve("MONCASH");
		submitReceipt(r);
		assertThat(alerts(manager, r.reference(), "RECEIPT_SUBMITTED")).isEqualTo(1);
		assertThat(alerts(owner, r.reference(), "PAYMENT_REQUIRED")).isEqualTo(1);
		// counter staff work reservations, not payment verification: they see the reservation alert and none of the payment ones
		assertThat(alerts(counterStaff, r.reference(), "RESERVATION_NEW")).isEqualTo(1);
		assertThat(alerts(counterStaff, r.reference(), "RECEIPT_SUBMITTED")).isZero();
		assertThat(alerts(counterStaff, r.reference(), "PAYMENT_REQUIRED")).isZero();
		get("/api/v1/admin/alerts", null).andExpect(status().isUnauthorized());
		get("/api/v1/admin/alerts", token(UUID.randomUUID())).andExpect(status().isForbidden());

		var page = body(get("/api/v1/admin/alerts?size=100", manager).andReturn());
		String receiptAlert = null;
		for (var a : page.get("items")) {
			if (a.get("reference").asString().equals(r.reference()) && a.get("type").asString().equals("RECEIPT_SUBMITTED")) {
				receiptAlert = a.get("id").asString();
			}
		}
		assertThat(receiptAlert).isNotNull();
		post("/api/v1/admin/alerts/" + receiptAlert + "/acknowledge", Map.of(), counterStaff, null).andExpect(status().isNotFound());   // not theirs
		long before = body(get("/api/v1/admin/alerts/count", manager).andReturn()).get("open").asLong();
		post("/api/v1/admin/alerts/" + receiptAlert + "/acknowledge", Map.of(), manager, null).andExpect(status().isOk());
		post("/api/v1/admin/alerts/" + receiptAlert + "/acknowledge", Map.of(), manager, null).andExpect(status().isOk());   // idempotent
		assertThat(body(get("/api/v1/admin/alerts/count", manager).andReturn()).get("open").asLong()).isEqualTo(before - 1);
		post("/api/v1/admin/alerts/acknowledge-all", Map.of(), counterStaff, null).andExpect(status().isOk());
		assertThat(alerts(manager, r.reference(), "PAYMENT_REQUIRED")).isEqualTo(1);   // still there: not the counter staff's audience
	}

	@Test
	void everyCustomerMessageOfTheJourneyIsQueuedOnceInTheBusinessTransaction() throws Exception {
		var r = reserve("MONCASH");
		submitReceipt(r);
		decide(r, "start-review", Map.of(), manager).andExpect(status().isOk());
		decide(r, "reject", Map.of("reason", "Montant incorrect", "allowResubmission", true), manager).andExpect(status().isOk());
		submitReceipt(r);
		confirm(r, manager).andExpect(status().isOk());
		reservations.accept(r.id(), staff, null);
		reservations.markReady(r.id(), staff, null, null);
		var types = customerMessages(r);
		assertThat(types).containsExactlyInAnyOrder(NotificationType.RESERVATION_SUBMITTED, NotificationType.MANUAL_PAYMENT_INSTRUCTIONS, NotificationType.MANUAL_PAYMENT_RECEIPT_SUBMITTED,
				NotificationType.MANUAL_PAYMENT_RECEIPT_SUBMITTED, NotificationType.MANUAL_PAYMENT_UNDER_REVIEW, NotificationType.MANUAL_PAYMENT_REJECTED, NotificationType.PAYMENT_RECEIVED,
				NotificationType.RESERVATION_CONFIRMED, NotificationType.RESERVATION_READY_FOR_PICKUP);
		var dedupe = notifications.list(new NotificationQuery(null, null, r.id()), new PageRequest(0, 100)).items().stream().map(n -> n.dedupeKey()).toList();
		assertThat(dedupe).doesNotHaveDuplicates();
	}

	// ---- financial traceability --------------------------------------------------------------------------------------

	@Test
	void everyStepIsAuditedWithoutPersonalTextAndTheHistoryNamesTheVerifier() throws Exception {
		var r = reserve("MONCASH");
		submitReceipt(r);
		decide(r, "reject", Map.of("reason", "Texte du motif confidentiel", "allowResubmission", true), manager).andExpect(status().isOk());
		submitReceipt(r);
		confirm(r, manager).andExpect(status().isOk());
		var detail = body(get(admin(r), owner).andReturn());
		var confirmed = new ArrayList<JsonNode>();
		detail.get("history").forEach(e -> {
			if (e.get("type").asString().equals("CONFIRMED") || e.get("type").asString().equals("REJECTED")) {
				confirmed.add(e);
			}
		});
		assertThat(confirmed).hasSize(2);
		for (var e : confirmed) {
			assertThat(e.get("actorUserId").asString()).isEqualTo(managerId.toString());
			assertThat(e.get("at").asString()).isNotBlank();
		}
		assertThat(confirmed.get(0).get("reason").asString()).isEqualTo("Texte du motif confidentiel");
		assertThat(confirmed.get(1).get("amount").asString()).isEqualTo("25000.00");
		assertThat(detail.get("receipts")).hasSize(2);
		assertThat(detail.get("decidedBy").asString()).isEqualTo(managerId.toString());
	}
}
