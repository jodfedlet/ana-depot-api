package com.anadepot.core.catalog.serviceImpl;

import com.anadepot.core.catalog.model.ProductImage;
import com.anadepot.core.catalog.model.UploadIntent;
import com.anadepot.core.catalog.model.UploadStatus;
import com.anadepot.core.catalog.repository.ObjectStorage;
import com.anadepot.core.catalog.repository.ProductRepository;
import com.anadepot.core.catalog.repository.StagingStorage;
import com.anadepot.core.catalog.repository.UploadIntentRepository;
import com.anadepot.core.catalog.service.ImageSanitizer;
import com.anadepot.core.catalog.service.UploadService;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.AuditEvent;
import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.DomainEvent;
import com.anadepot.core.shared.DomainEventRecorder;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.Fingerprint;
import com.anadepot.core.shared.IdempotencyService;
import com.anadepot.core.shared.LocalizedText;
import com.anadepot.core.shared.NotFoundException;
import com.anadepot.core.shared.TransactionBoundary;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public class UploadServiceImpl implements UploadService {

	private static final Map<String, String> EXTENSIONS = Map.of("image/jpeg", "jpg", "image/png", "png");   // only what the sanitizer can decode; WebP is refused
	private static final int HEAD_BYTES = 16;
	private static final String STAGING_PREFIX = "product-uploads/";
	private static final String PUBLISHED_PREFIX = "product-images/";

	private final UploadIntentRepository intents;
	private final ProductRepository products;
	private final ObjectStorage storage;
	private final StagingStorage staging;
	private final AuditRecorder audit;
	private final DomainEventRecorder events;
	private final IdempotencyService idempotency;
	private final TransactionBoundary tx;
	private final Clock clock;
	private final Duration urlTtl;
	private final long maxBytes;
	private final List<String> allowedTypes;
	private final Duration abandonedAfter;
	private final ImageSanitizer sanitizer;

	public UploadServiceImpl(UploadIntentRepository intents, ProductRepository products, ObjectStorage storage, StagingStorage staging, AuditRecorder audit,
			DomainEventRecorder events, IdempotencyService idempotency, TransactionBoundary tx, Clock clock, Duration urlTtl, long maxBytes, List<String> allowedTypes, Duration abandonedAfter,
			ImageSanitizer sanitizer) {
		this.intents = intents;
		this.products = products;
		this.storage = storage;
		this.staging = staging;
		this.audit = audit;
		this.events = events;
		this.idempotency = idempotency;
		this.tx = tx;
		this.clock = clock;
		this.urlTtl = urlTtl;
		this.maxBytes = maxBytes;
		this.allowedTypes = allowedTypes;
		this.abandonedAfter = abandonedAfter;
		this.sanitizer = sanitizer;
	}

	@Override
	public Ticket requestProductImage(UUID productId, String contentType, long declaredSize, Actor actor, String idempotencyKey) {
		if (actor == null || actor.userId() == null) {
			throw new DomainRuleViolation("authentication_required", "Uploads require an authenticated user");
		}
		var type = contentType == null ? "" : contentType.strip().toLowerCase();
		if (!allowedTypes.contains(type) || !EXTENSIONS.containsKey(type)) {
			throw new DomainRuleViolation("upload_type_not_allowed", "Allowed image types: " + allowedTypes);
		}
		if (declaredSize < 1 || declaredSize > maxBytes) {
			throw new DomainRuleViolation("upload_too_large", "Image size must be between 1 byte and " + maxBytes + " bytes");
		}
		if (!staging.configured()) {
			throw new DomainRuleViolation("storage_not_configured", "Uploads need a private storage bucket");
		}
		var fingerprint = Fingerprint.of(productId, type, declaredSize);
		var created = new boolean[1];
		var intent = idempotency.run(idempotencyKey, "user:" + actor.userId(), "upload.request", fingerprint, () -> tx.inTransaction(() -> {
			products.findById(productId).orElseThrow(() -> new NotFoundException("Product", productId));
			var now = clock.instant();
			var id = UUID.randomUUID();
			// The key is generated HERE: the client cannot choose, guess or overwrite an object path.
			var key = STAGING_PREFIX + productId + "/" + id + "." + EXTENSIONS.get(type);
			created[0] = true;
			return intents.save(new UploadIntent(id, productId, key, type, declaredSize, UploadStatus.REQUESTED, now.plus(urlTtl), actor.userId(), null, null, now, null, null)).id();
		}), id -> intents.findById(id).orElseThrow());
		if (intent.status() == UploadStatus.VERIFIED) {
			return new Ticket(intent, null);
		}
		requireRequested(intent);
		if (!intent.objectKey().startsWith(STAGING_PREFIX)) {   // a repeat of a request made before private staging: never presign that key again
			throw new DomainRuleViolation("upload_not_pending", "This upload can no longer be completed; request a new upload");
		}
		var ttl = urlTtl;
		if (!created[0]) {   // a repeated request never gets a URL that outlives the original one
			ttl = Duration.between(clock.instant(), intent.expiresAt());
			if (ttl.compareTo(Duration.ofSeconds(1)) < 0) {
				throw new DomainRuleViolation("upload_expired", "The upload window has expired; request a new upload");
			}
		}
		return new Ticket(intent, staging.presignPut(intent.objectKey(), intent.declaredContentType(), intent.maxBytes(), ttl));
	}

	/**
	 * Three steps, no storage call inside a database transaction:
	 * (1) short transaction: authorize and check the intent; (2) NO transaction: read what was really uploaded from private storage, verify it, sanitize it and write the
	 * sanitized copy under a NEW public key; (3) short transaction: record the verdict (attach the image, or mark REJECTED) under a row lock.
	 * The temporary object is never published: its upload URL stays usable until it expires, so only the bytes verified here are kept.
	 * A rejection is committed BEFORE the exception is thrown, so the REJECTED status is never rolled back.
	 */
	@Override
	public UploadIntent completeProductImage(UUID intentId, Actor actor) {
		return complete(null, intentId, actor);
	}

	@Override
	public UploadIntent completeProductImage(UUID productId, UUID intentId, Actor actor) {
		return complete(productId, intentId, actor);
	}

	private UploadIntent complete(UUID expectedProductId, UUID intentId, Actor actor) {
		var pending = tx.inTransaction(() -> {
			var intent = intents.findById(intentId).orElseThrow(() -> new NotFoundException("Upload", intentId));
			if (actor == null || !intent.requestedBy().equals(actor.userId()) || (expectedProductId != null && !intent.productId().equals(expectedProductId))) {
				throw new NotFoundException("Upload", intentId); // same answer as "does not exist": other people's uploads are not revealed
			}
			if (intent.status() == UploadStatus.VERIFIED) {
				return intent; // repeating completion is harmless
			}
			requireRequested(intent);
			if (clock.instant().isAfter(intent.expiresAt().plus(abandonedAfter))) {
				throw new DomainRuleViolation("upload_expired", "The upload window has expired; request a new upload");
			}
			return intent;
		});
		if (pending.status() == UploadStatus.VERIFIED) {
			return pending;
		}
		var checked = check(pending);   // network calls: outside any transaction
		String publishedKey = null;
		if (checked.problem() == null) {
			publishedKey = PUBLISHED_PREFIX + pending.productId() + "/" + UUID.randomUUID() + ".jpg";
			storage.put(publishedKey, checked.image().body(), checked.image().contentType());
		}

		var key = publishedKey;
		var verdict = tx.inTransaction(() -> {
			try {
				return record(intentId, actor, checked, key);
			} catch (RuntimeException e) {
				discard(key);   // the transaction rolls back: nothing refers to this copy
				throw e;
			}
		});
		if (!Objects.equals(key, verdict.intent().publishedKey())) {
			discard(key);   // a concurrent completion won
		}
		if (verdict.problem() != null || verdict.intent().status() == UploadStatus.VERIFIED) {
			deleteTemporaryQuietly(verdict.intent());
		}
		if (verdict.problem() != null) {
			throw new DomainRuleViolation(verdict.problem(), "The uploaded file was rejected: " + verdict.problem());
		}
		return verdict.intent();
	}

	private Verdict record(UUID intentId, Actor actor, Checked checked, String publishedKey) {
		var intent = intents.findByIdForUpdate(intentId).orElseThrow(() -> new NotFoundException("Upload", intentId));
		if (intent.status() == UploadStatus.VERIFIED) {
			return new Verdict(intent, null); // a concurrent completion won
		}
		requireRequested(intent);
		var now = clock.instant();
		if (checked.problem() != null) {
			var rejected = intents.save(intent.with(UploadStatus.REJECTED, checked.size(), checked.contentType(), now));
			audit.record(AuditEvent.of("UPLOAD_REJECTED", "upload", intent.id(), actor, Map.of(), Map.of("reason", checked.problem()), checked.problem()));
			return new Verdict(rejected, checked.problem());
		}
		var product = products.findById(intent.productId()).orElseThrow(() -> new NotFoundException("Product", intent.productId()));
		var image = new ProductImage(UUID.randomUUID(), storage.publicUrl(publishedKey), LocalizedText.empty(), product.images().size(), publishedKey);
		products.save(product.withImage(image, now));
		var size = checked.image().body().length;
		var verified = intents.save(intent.publishedAs(publishedKey, size, checked.image().contentType(), now));
		audit.record(AuditEvent.of("PRODUCT_IMAGE_ADDED", "product", intent.productId(), actor, Map.of(), Map.of("objectKey", publishedKey, "size", size), null));
		events.record(new DomainEvent("product.image.uploaded", "product", intent.productId(), now.toEpochMilli(),
				Map.of("imageId", image.id().toString(), "contentType", checked.image().contentType(), "size", size)));
		return new Verdict(verified, null);
	}

	/** What the temporary object really is: size and stored type from the store, signature and decoding from the bytes that were actually read. */
	private Checked check(UploadIntent intent) {
		var stored = staging.inspect(intent.objectKey(), HEAD_BYTES).orElse(null);
		if (stored == null) {
			return new Checked("upload_missing", null, null, null);
		}
		var problem = verify(intent, stored.size(), stored.contentType(), stored.head());
		if (problem != null) {
			return new Checked(problem, stored.size(), stored.contentType(), null);
		}
		var bytes = staging.read(intent.objectKey()).orElse(null);
		if (bytes == null) {
			return new Checked("upload_missing", null, null, null);
		}
		problem = verify(intent, bytes.length, stored.contentType(), bytes);
		if (problem != null) {
			return new Checked(problem, (long) bytes.length, stored.contentType(), null);
		}
		// the re-encoded copy may be larger than the (already checked) upload, e.g. a tightly compressed PNG: it is bounded by the configured maximum, not by the declared size
		var sanitized = sanitizer.sanitize(bytes, maxBytes);
		return new Checked(sanitized.problem(), (long) bytes.length, stored.contentType(), sanitized.ok() ? sanitized : null);
	}

	private record Checked(String problem, Long size, String contentType, ImageSanitizer.Result image) {
	}

	private record Verdict(UploadIntent intent, String problem) {
	}

	private static void requireRequested(UploadIntent intent) {
		if (intent.status() != UploadStatus.REQUESTED) {
			throw new DomainRuleViolation("upload_not_pending", "This upload can no longer be completed (" + intent.status() + ")");
		}
	}

	/** Size within the declared limit, stored type equal to the declared one, and the FILE SIGNATURE matches that type (the client's MIME claim is not trusted). */
	private static String verify(UploadIntent intent, long size, String contentType, byte[] head) {
		if (size < 1 || size > intent.maxBytes()) {
			return "upload_too_large";
		}
		if (contentType == null || !contentType.equalsIgnoreCase(intent.declaredContentType())) {
			return "upload_type_mismatch";
		}
		if (!signatureMatches(intent.declaredContentType(), head)) {
			return "upload_signature_mismatch";
		}
		return null;
	}

	static boolean signatureMatches(String type, byte[] h) {
		if (h == null) {
			return false;
		}
		return switch (type) {
			case "image/jpeg" -> h.length >= 3 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF;
			case "image/png" -> h.length >= 8 && (h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G' && h[4] == 0x0D && h[5] == 0x0A && h[6] == 0x1A && h[7] == 0x0A;
			default -> false;
		};
	}

	@Override
	public int expireAbandoned() {
		var cutoff = clock.instant().minus(abandonedAfter);
		int count = 0;
		for (var stale : intents.findStaleRequested(cutoff)) {
			var expired = tx.inTransaction(() -> {
				var current = intents.findByIdForUpdate(stale.id()).orElseThrow();
				if (current.status() != UploadStatus.REQUESTED) {
					return false;
				}
				intents.save(current.with(UploadStatus.EXPIRED, null, null, clock.instant()));
				return true;
			});
			if (expired) {
				count++;
			}
		}
		// Also removes whatever was PUT again with a still-valid URL after an upload had been completed or rejected.
		for (var finished : intents.findUndeletedTemporaries(cutoff)) {
			deleteTemporary(finished);
			intents.markTemporaryDeleted(finished.id(), clock.instant());
		}
		return count;
	}

	private void deleteTemporary(UploadIntent intent) {
		// an intent created before private staging existed uploaded straight into the public bucket; it was never published unless VERIFIED, and those are never listed here
		if (intent.objectKey().startsWith(PUBLISHED_PREFIX)) {
			if (intent.status() != UploadStatus.VERIFIED) {
				storage.delete(intent.objectKey());
			}
		} else {
			staging.delete(intent.objectKey());
		}
	}

	private void deleteTemporaryQuietly(UploadIntent intent) {
		try {
			deleteTemporary(intent);
		} catch (RuntimeException ignored) {
			// the object is private and unreferenced; the scheduled cleanup removes it
		}
	}

	private void discard(String publishedKey) {
		if (publishedKey == null) {
			return;
		}
		try {
			storage.delete(publishedKey);
		} catch (RuntimeException ignored) {
			// an unreferenced sanitized copy under a random key: not worth hiding the original outcome
		}
	}
}
