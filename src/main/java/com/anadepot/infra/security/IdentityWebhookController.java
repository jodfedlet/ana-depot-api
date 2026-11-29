package com.anadepot.infra.security;

import com.anadepot.core.staff.model.IdentityAccess;
import com.anadepot.core.staff.service.IdentityAccessSync;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receives the sign-in provider's database webhook for its {@code auth.users} table (INSERT, UPDATE, DELETE) and keeps the staff records in line with the user's trusted administrator
 * role ({@link IdentityRoles}), disabled state and deletion.
 *
 * Authentication: the webhook cannot carry a user token, so the request must present the shared secret in {@code X-Webhook-Secret} (compared in constant time). Without a configured
 * secret the endpoint does not exist (404), so it can never be an open door. Everything the sender cannot be trusted with stays out: the body is only the user record, and the only
 * thing it can change is "who holds which role / who is disabled", exactly what the same provider already tells us through signed tokens.
 *
 * Duplicates, retries and out-of-order deliveries converge (see {@link IdentityAccessSync}); a failure answers 500 so the sender can retry, and the per-request reconciliation of verified
 * tokens covers a delivery that never arrives. Nothing from the payload except the user id is logged (no e-mail, no metadata).
 */
@RestController
class IdentityWebhookController {

	private static final Logger log = LoggerFactory.getLogger(IdentityWebhookController.class);
	static final String PATH = "/api/v1/webhooks/supabase/auth";
	static final String SECRET_HEADER = "X-Webhook-Secret";

	private final IdentityAccessSync sync;
	private final IdentitySyncProperties properties;
	private final JsonMapper json = JsonMapper.builder().build();

	IdentityWebhookController(IdentityAccessSync sync, IdentitySyncProperties properties) {
		this.sync = sync;
		this.properties = properties;
	}

	@PostMapping(PATH)
	ResponseEntity<Map<String, String>> receive(@RequestBody byte[] raw, @RequestHeader(value = SECRET_HEADER, required = false) String secret) {
		if (!properties.webhookConfigured()) {
			return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
		}
		if (!sameSecret(secret, properties.webhookSecret().strip())) {
			log.warn("Identity webhook rejected: the shared secret did not match");
			return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
		}
		JsonNode root;
		try {
			root = json.readTree(new String(raw, StandardCharsets.UTF_8));
		} catch (RuntimeException e) {
			return bad("malformed_body");
		}
		if (!root.isObject()) {
			return bad("malformed_body");
		}
		if (!"auth".equals(text(root, "schema")) || !"users".equals(text(root, "table"))) {
			return ok("IGNORED");
		}
		var type = text(root, "type");
		if (!"INSERT".equals(type) && !"UPDATE".equals(type) && !"DELETE".equals(type)) {
			return ok("IGNORED");
		}
		var deleted = "DELETE".equals(type);
		var record = root.path(deleted ? "old_record" : "record");
		// WHEN the change happened: the trigger documented in docs/auth.md sends it as event_at. The user row's updated_at is only a fallback (the provider's own webhook sends it): raw SQL
		// edits of a user do not bump it, and an event time that is too old would let a token issued BEFORE a grant undo the grant.
		var eventAt = instant(text(root, "event_at"));
		var userId = uuid(text(record, "id"));
		if (userId == null) {
			return bad("user_id_invalid");
		}
		try {
			IdentityAccess access;
			if (deleted) {
				access = IdentityAccess.fromEvent(userId, null, false, true, eventAt == null ? Instant.now() : eventAt);
			} else {
				var metadata = record.has("raw_app_meta_data") ? record.get("raw_app_meta_data") : record.get("app_metadata");
				if (metadata == null || !metadata.isObject()) {
					return bad("app_metadata_missing");   // a partial record must never read as "no roles" and withdraw access
				}
				var names = new ArrayList<String>();
				metadata.path(IdentityRoles.KEY).forEach(n -> names.add(n.asString("")));
				if (metadata.path(IdentityRoles.KEY).isString()) {
					names.add(metadata.path(IdentityRoles.KEY).asString(""));
				}
				var role = IdentityRoles.fromAppMetadata(Map.of(IdentityRoles.KEY, names)).orElse(null);
				var at = eventAt != null ? eventAt : instant(text(record, "updated_at"));
				var disabled = isDisabled(text(record, "banned_until")) || !blank(text(record, "deleted_at"));
				access = IdentityAccess.fromEvent(userId, role, disabled, !blank(text(record, "deleted_at")), at);
			}
			var outcome = sync.apply(access);
			log.info("Identity webhook {} for user {}: {}", type, userId, outcome);
			return ok(outcome.name());
		} catch (RuntimeException e) {
			log.error("Identity webhook for user {} could not be applied: {}", userId, e.getClass().getSimpleName());
			return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("code", "sync_failed"));
		}
	}

	/** Constant time (digests of equal length), so the comparison does not reveal how much of a guess was right. */
	static boolean sameSecret(String presented, String expected) {
		if (presented == null) {
			return false;
		}
		try {
			var digest = MessageDigest.getInstance("SHA-256");
			return MessageDigest.isEqual(digest.digest(presented.getBytes(StandardCharsets.UTF_8)), digest.digest(expected.getBytes(StandardCharsets.UTF_8)));
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static boolean isDisabled(String bannedUntil) {
		var until = instant(bannedUntil);
		return until != null && until.isAfter(Instant.now());
	}

	private static Instant instant(String value) {
		if (blank(value)) {
			return null;
		}
		try {
			return OffsetDateTime.parse(value.strip()).toInstant();
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static UUID uuid(String value) {
		try {
			return value == null ? null : UUID.fromString(value);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static String text(JsonNode node, String field) {
		var v = node.path(field);
		return v.isString() ? v.asString() : null;
	}

	private static boolean blank(String s) {
		return s == null || s.isBlank();
	}

	private static ResponseEntity<Map<String, String>> ok(String result) {
		return ResponseEntity.ok(Map.of("result", result));
	}

	private static ResponseEntity<Map<String, String>> bad(String code) {
		return ResponseEntity.badRequest().body(Map.of("code", code));
	}
}
