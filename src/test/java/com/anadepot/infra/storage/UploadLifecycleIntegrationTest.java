package com.anadepot.infra.storage;

import static com.anadepot.testsupport.TestData.htg;
import static com.anadepot.testsupport.TestData.price;
import static com.anadepot.testsupport.TestData.product;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.core.catalog.model.Product;
import com.anadepot.core.catalog.model.ProductStatus;
import com.anadepot.core.catalog.model.UploadIntent;
import com.anadepot.core.catalog.model.UploadStatus;
import com.anadepot.core.catalog.repository.ObjectStorage;
import com.anadepot.core.catalog.repository.StagingStorage;
import com.anadepot.core.catalog.repository.UploadIntentRepository;
import com.anadepot.core.catalog.service.UploadService;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.NotFoundException;
import com.anadepot.infra.AbstractIntegrationTest;
import com.anadepot.infra.persistence.AuditEventJpaRepository;
import com.anadepot.testsupport.TestData;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/** Upload authorization, key control, expiry, content verification and attachment, against a controllable in-memory store. */
@Import(UploadLifecycleIntegrationTest.FakeStorageConfig.class)
class UploadLifecycleIntegrationTest extends AbstractIntegrationTest {

	/** In-memory PUBLIC image store for tests (the real adapter is exercised against MinIO elsewhere). */
	static class FakeObjectStorage implements ObjectStorage {
		final Map<String, StoredObject> objects = new ConcurrentHashMap<>();
		final Map<String, byte[]> bodies = new ConcurrentHashMap<>();

		@Override
		public Optional<StoredObject> inspect(String objectKey, int headBytes) {
			return Optional.ofNullable(objects.get(objectKey));
		}

		@Override
		public Optional<byte[]> read(String objectKey) {
			return Optional.ofNullable(bodies.get(objectKey));
		}

		@Override
		public void put(String objectKey, byte[] body, String contentType) {
			bodies.put(objectKey, body);
			objects.put(objectKey, new StoredObject(body.length, contentType, java.util.Arrays.copyOf(body, Math.min(16, body.length))));
		}

		@Override
		public void delete(String objectKey) {
			objects.remove(objectKey);
			bodies.remove(objectKey);
		}

		@Override
		public String publicUrl(String objectKey) {
			return "https://cdn.test/" + objectKey;
		}
	}

	/** In-memory PRIVATE temporary store: the only place a browser can write. */
	static class FakeStagingStorage implements StagingStorage {
		final FakeObjectStorage objects = new FakeObjectStorage();
		volatile boolean failReads;

		@Override
		public boolean configured() {
			return true;
		}

		@Override
		public ObjectStorage.PresignedUpload presignPut(String objectKey, String contentType, long sizeBytes, Duration ttl) {
			return new ObjectStorage.PresignedUpload("https://storage.test/put/" + objectKey, "PUT", Map.of("Content-Type", contentType), Instant.now().plus(ttl));
		}

		@Override
		public Optional<ObjectStorage.StoredObject> inspect(String objectKey, int headBytes) {
			return objects.inspect(objectKey, headBytes);
		}

		@Override
		public Optional<byte[]> read(String objectKey) {
			if (failReads) {
				throw new DomainRuleViolation("storage_unavailable", "Object storage is temporarily unavailable");
			}
			return objects.read(objectKey);
		}

		@Override
		public void delete(String objectKey) {
			objects.delete(objectKey);
		}

		/** What the browser does with the presigned URL. */
		void clientUploads(String key, String contentType, byte[] bytes, long reportedSize) {
			objects.bodies.put(key, bytes);
			objects.objects.put(key, new ObjectStorage.StoredObject(reportedSize, contentType, java.util.Arrays.copyOf(bytes, Math.min(16, bytes.length))));
		}
	}

	@TestConfiguration
	static class FakeStorageConfig {
		@Bean
		@Primary
		FakeObjectStorage fakeObjectStorage() {
			return new FakeObjectStorage();
		}

		@Bean
		@Primary
		FakeStagingStorage fakeStagingStorage() {
			return new FakeStagingStorage();
		}
	}

	static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1};

	/** A real, tiny JPEG the sanitizer can decode. The constant above is only a signature. */
	static byte[] realJpeg() throws java.io.IOException {
		var image = new java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_RGB);
		var out = new java.io.ByteArrayOutputStream();
		javax.imageio.ImageIO.write(image, "jpeg", out);
		return out.toByteArray();
	}
	static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R'};

	@Autowired UploadService uploads;
	@Autowired UploadIntentRepository intents;
	@Autowired FakeObjectStorage published;
	@Autowired FakeStagingStorage staging;
	@Autowired UploadIntentJpaRepository intentJpa;
	@Autowired AuditEventJpaRepository audit;

	private Product aProduct() {
		var category = TestData.category().category();
		catalog.saveCategory(category);
		return catalog.saveProduct(product(category.id(), ProductStatus.ACTIVE, price(htg("10.00"), null, 1)), staff);
	}

	// ---------------------------------------------------------------- request

	@Test
	void theBackendChoosesTheObjectKey_andThePresignedUrlIsShortLived() {
		var p = aProduct();
		var one = uploads.requestProductImage(p.id(), "image/jpeg", 1000, staff, key());
		var two = uploads.requestProductImage(p.id(), "image/jpeg", 1000, staff, key());

		assertThat(one.intent().objectKey()).matches("product-uploads/" + p.id() + "/[0-9a-f\\-]{36}\\.jpg");
		assertThat(one.intent().publishedKey()).as("nothing is public before verification").isNull();
		assertThat(two.intent().objectKey()).isNotEqualTo(one.intent().objectKey());       // never reused, so nothing is overwritten
		assertThat(one.upload().url()).endsWith(one.intent().objectKey());
		assertThat(one.upload().method()).isEqualTo("PUT");
		assertThat(one.upload().expiresAt()).isBetween(Instant.now().plus(Duration.ofMinutes(9)), Instant.now().plus(Duration.ofMinutes(11)));
		assertThat(one.intent().expiresAt()).isEqualTo(one.intent().createdAt().plus(Duration.ofMinutes(10)));
		assertThat(one.intent().status()).isEqualTo(UploadStatus.REQUESTED);
	}

	@Test
	void typeSizeAuthenticationAndProductAreValidatedBeforeAnythingIsPresigned() {
		var p = aProduct();
		assertThatThrownBy(() -> uploads.requestProductImage(p.id(), "text/html", 100, staff, key())).extracting("code").isEqualTo("upload_type_not_allowed");
		assertThatThrownBy(() -> uploads.requestProductImage(p.id(), "image/svg+xml", 100, staff, key())).extracting("code").isEqualTo("upload_type_not_allowed");
		assertThatThrownBy(() -> uploads.requestProductImage(p.id(), "image/jpeg", 0, staff, key())).extracting("code").isEqualTo("upload_too_large");
		assertThatThrownBy(() -> uploads.requestProductImage(p.id(), "image/jpeg", 5_242_881, staff, key())).extracting("code").isEqualTo("upload_too_large");
		assertThatThrownBy(() -> uploads.requestProductImage(p.id(), "image/jpeg", 100, Actor.guest(), key())).extracting("code").isEqualTo("authentication_required");
		assertThatThrownBy(() -> uploads.requestProductImage(UUID.randomUUID(), "image/jpeg", 100, staff, key())).isInstanceOf(NotFoundException.class);
	}

	@Test
	void aRetriedRequestWithTheSameKeyReusesTheIntent() {
		var p = aProduct();
		var key = key();
		var first = uploads.requestProductImage(p.id(), "image/png", 2000, staff, key);
		var retry = uploads.requestProductImage(p.id(), "image/png", 2000, staff, key);
		assertThat(retry.intent().id()).isEqualTo(first.intent().id());
		assertThat(retry.intent().objectKey()).isEqualTo(first.intent().objectKey());
	}

	// ---------------------------------------------------------------- completion

	@Test
	void aVerifiedUploadIsAttachedToTheProductAndCompletionIsRepeatable() throws Exception {
		var p = aProduct();
		var jpeg = realJpeg();
		var ticket = uploads.requestProductImage(p.id(), "image/jpeg", jpeg.length, staff, key());
		staging.clientUploads(ticket.intent().objectKey(), "image/jpeg", jpeg, jpeg.length);

		var done = uploads.completeProductImage(ticket.intent().id(), staff);

		assertThat(done.status()).isEqualTo(UploadStatus.VERIFIED);
		assertThat(done.verifiedSize()).isPositive().isLessThanOrEqualTo(jpeg.length);
		var images = catalog.getProduct(p.id()).images();
		assertThat(images).hasSize(1);
		assertThat(done.publishedKey()).matches("product-images/" + p.id() + "/[0-9a-f\\-]{36}\\.jpg").doesNotContain(ticket.intent().id().toString());
		assertThat(images.getFirst().url()).isEqualTo("https://cdn.test/" + done.publishedKey());
		assertThat(published.objects).containsKey(done.publishedKey()).doesNotContainKey(ticket.intent().objectKey());
		assertThat(staging.objects.objects).doesNotContainKey(ticket.intent().objectKey());                     // the temporary object is gone
		assertThat(images.getFirst().position()).isZero();
		// repeating is harmless: no second image
		assertThat(uploads.completeProductImage(ticket.intent().id(), staff).status()).isEqualTo(UploadStatus.VERIFIED);
		assertThat(catalog.getProduct(p.id()).images()).hasSize(1);
		assertThat(audit.findByTargetTypeAndTargetIdOrderByOccurredAtAsc("product", p.id().toString())).extracting(e -> e.getAction()).contains("PRODUCT_IMAGE_ADDED");
	}

	@Test
	void theClientsClaimedTypeIsNotTrusted_theFileSignatureMustMatch() {
		var p = aProduct();
		var ticket = uploads.requestProductImage(p.id(), "image/jpeg", 100, staff, key());
		staging.clientUploads(ticket.intent().objectKey(), "image/jpeg", PNG, 100);   // claims JPEG, bytes are PNG

		assertThatThrownBy(() -> uploads.completeProductImage(ticket.intent().id(), staff)).isInstanceOf(DomainRuleViolation.class)
				.extracting("code").isEqualTo("upload_signature_mismatch");

		assertThat(intentJpa.findById(ticket.intent().id()).orElseThrow().status).isEqualTo(UploadStatus.REJECTED);   // the rejection was committed
		assertThat(staging.objects.objects).doesNotContainKey(ticket.intent().objectKey());                         // the bad object was deleted
		assertThat(published.objects.keySet()).noneMatch(k -> k.contains(p.id().toString()));                      // and nothing was published
		assertThat(catalog.getProduct(p.id()).images()).isEmpty();
		assertThatThrownBy(() -> uploads.completeProductImage(ticket.intent().id(), staff)).extracting("code").isEqualTo("upload_not_pending");
	}

	@Test
	void contentTypeSizeAndExistenceAreVerifiedAgainstWhatWasReallyStored() {
		var p = aProduct();
		var wrongType = uploads.requestProductImage(p.id(), "image/jpeg", 100, staff, key());
		staging.clientUploads(wrongType.intent().objectKey(), "image/png", JPEG, 100);
		assertThatThrownBy(() -> uploads.completeProductImage(wrongType.intent().id(), staff)).extracting("code").isEqualTo("upload_type_mismatch");

		var tooBig = uploads.requestProductImage(p.id(), "image/jpeg", 100, staff, key());
		staging.clientUploads(tooBig.intent().objectKey(), "image/jpeg", JPEG, 9_999_999);   // declared 100 bytes, actually huge
		assertThatThrownBy(() -> uploads.completeProductImage(tooBig.intent().id(), staff)).extracting("code").isEqualTo("upload_too_large");

		var never = uploads.requestProductImage(p.id(), "image/jpeg", 100, staff, key());   // the client never uploaded anything
		assertThatThrownBy(() -> uploads.completeProductImage(never.intent().id(), staff)).extracting("code").isEqualTo("upload_missing");
		assertThat(catalog.getProduct(p.id()).images()).isEmpty();
	}

	@Test
	void onlyTheRequesterCanCompleteAnUpload_othersGetNotFound() {
		var p = aProduct();
		var ticket = uploads.requestProductImage(p.id(), "image/jpeg", 100, staff, key());
		staging.clientUploads(ticket.intent().objectKey(), "image/jpeg", JPEG, 100);
		assertThatThrownBy(() -> uploads.completeProductImage(ticket.intent().id(), Actor.staff(UUID.randomUUID()))).isInstanceOf(NotFoundException.class);
		assertThatThrownBy(() -> uploads.completeProductImage(ticket.intent().id(), Actor.guest())).isInstanceOf(NotFoundException.class);
		assertThat(catalog.getProduct(p.id()).images()).isEmpty();
	}

	@Test
	void simultaneousCompletionsAttachTheImageOnce() throws Exception {
		var p = aProduct();
		var jpeg = realJpeg();
		var ticket = uploads.requestProductImage(p.id(), "image/jpeg", jpeg.length, staff, key());
		staging.clientUploads(ticket.intent().objectKey(), "image/jpeg", jpeg, jpeg.length);
		var pool = java.util.concurrent.Executors.newFixedThreadPool(6);
		var futures = new java.util.ArrayList<java.util.concurrent.Future<UploadStatus>>();
		for (int i = 0; i < 6; i++) {
			futures.add(pool.submit(() -> uploads.completeProductImage(ticket.intent().id(), staff).status()));
		}
		for (var f : futures) {
			assertThat(f.get(60, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(UploadStatus.VERIFIED);
		}
		pool.shutdown();
		assertThat(catalog.getProduct(p.id()).images()).hasSize(1);
	}

	// ---------------------------------------------------------------- regression: a presigned URL stays usable after completion

	@Test
	void usingTheUploadUrlAgainAfterCompletionCannotChangeThePublishedImage() throws Exception {
		var p = aProduct();
		var jpeg = realJpeg();
		var key = key();
		var ticket = uploads.requestProductImage(p.id(), "image/jpeg", jpeg.length, staff, key);
		staging.clientUploads(ticket.intent().objectKey(), "image/jpeg", jpeg, jpeg.length);
		var done = uploads.completeProductImage(ticket.intent().id(), staff);
		var publishedBytes = published.bodies.get(done.publishedKey()).clone();

		var evil = new byte[jpeg.length];
		java.util.Arrays.fill(evil, (byte) 'x');
		staging.clientUploads(ticket.intent().objectKey(), "image/jpeg", evil, evil.length);        // the same URL, used again
		assertThat(uploads.completeProductImage(ticket.intent().id(), staff).publishedKey()).isEqualTo(done.publishedKey());

		assertThat(published.bodies.get(done.publishedKey())).isEqualTo(publishedBytes);
		assertThat(catalog.getProduct(p.id()).images()).hasSize(1).first().extracting(i -> i.url()).isEqualTo("https://cdn.test/" + done.publishedKey());
		var repeat = uploads.requestProductImage(p.id(), "image/jpeg", jpeg.length, staff, key);
		assertThat(repeat.upload()).as("a repeated request of a completed upload gets no new URL").isNull();
	}

	@Test
	void webpIsRefusedBeforeAnythingIsPresigned() {
		var p = aProduct();
		assertThatThrownBy(() -> uploads.requestProductImage(p.id(), "image/webp", 100, staff, key())).extracting("code").isEqualTo("upload_type_not_allowed");
	}

	/** Intents created before private staging hold a key in the public bucket; after the upgrade nothing there may be published and what was uploaded is removed. */
	@Test
	void anUnfinishedUploadFromBeforePrivateStagingIsNeverPublished_andItsPublicObjectIsRemoved() {
		var p = aProduct();
		var legacy = "product-images/" + p.id() + "/" + UUID.randomUUID() + ".jpg";
		var now = Instant.now();
		var id = intents.save(new UploadIntent(UUID.randomUUID(), p.id(), legacy, "image/jpeg", 100, UploadStatus.REQUESTED, now.plus(Duration.ofMinutes(5)), staff.userId(), null, null, now, null, null)).id();
		published.put(legacy, JPEG, "image/jpeg");

		assertThatThrownBy(() -> uploads.completeProductImage(id, staff)).extracting("code").isEqualTo("upload_missing");

		assertThat(published.objects).doesNotContainKey(legacy);
		assertThat(catalog.getProduct(p.id()).images()).isEmpty();
	}

	@Test
	void whenStorageFailsNothingIsPublished_andTheUploadCanBeCompletedLater() throws Exception {
		var p = aProduct();
		var jpeg = realJpeg();
		var ticket = uploads.requestProductImage(p.id(), "image/jpeg", jpeg.length, staff, key());
		staging.clientUploads(ticket.intent().objectKey(), "image/jpeg", jpeg, jpeg.length);
		staging.failReads = true;
		try {
			assertThatThrownBy(() -> uploads.completeProductImage(ticket.intent().id(), staff)).extracting("code").isEqualTo("storage_unavailable");
		} finally {
			staging.failReads = false;
		}
		assertThat(catalog.getProduct(p.id()).images()).isEmpty();
		assertThat(published.objects.keySet()).noneMatch(k -> k.contains(p.id().toString()));
		assertThat(uploads.completeProductImage(ticket.intent().id(), staff).status()).isEqualTo(UploadStatus.VERIFIED);
	}

	/** A rolling release or a rollback: the previous API version verifies into the public bucket without recording a published key. */
	@Test
	void anImageVerifiedByThePreviousVersionStaysPublished_andCompletingItAgainStillWorks() {
		var p = aProduct();
		var legacy = "product-images/" + p.id() + "/" + UUID.randomUUID() + ".jpg";
		var now = Instant.now();
		var past = now.minus(Duration.ofDays(1));
		var verified = intents.save(new UploadIntent(UUID.randomUUID(), p.id(), legacy, "image/jpeg", 100, UploadStatus.VERIFIED, past, staff.userId(), 100L, "image/jpeg", past, past, null));
		published.put(legacy, JPEG, "image/jpeg");

		assertThat(uploads.completeProductImage(verified.id(), staff).imageKey()).isEqualTo(legacy);
		uploads.expireAbandoned();                                                   // the cleanup never treats a published image as temporary
		assertThat(published.objects).containsKey(legacy);
	}
}
