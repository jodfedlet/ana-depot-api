package com.anadepot.infra.ratelimit;

import com.anadepot.core.shared.NotFoundException;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * The ONE failed-ownership-proof throttle for every guest endpoint that takes an order reference and a phone number (lookup, cancel, payment method,
 * online payment checkout and status, manual payment status, receipt and receipt preview). SEC-003 / SEC-005: before, only three endpoints counted
 * failures and only for anonymous callers, so any signed-in account (or the five payment endpoints) could guess a reference's phone number without limit.
 *
 * <ul>
 * <li>One window per REFERENCE ({@value #OPERATION}), whatever the caller's address or account: rotating either does not reset it.</li>
 * <li>Only a failed proof counts ({@code reservation_not_found} from the use case): validation errors and an owner's successful requests do not.</li>
 * <li>While the window is full every PHONE proof is refused with 429, even the right one (otherwise the lockout would not stop guessing). A signed-in caller
 * still reaches the use case, but with the phone removed: only "this order belongs to my account" can succeed, so an attacker cannot lock an owner out of
 * their own order, and a signed-in non-owner cannot keep guessing.</li>
 * </ul>
 */
@Component
public class ReferenceAttemptGuard {

	public static final String OPERATION = "reservation.lookup.reference";
	static final String NOT_FOUND_CODE = "reservation_not_found";
	private static final Pattern REFERENCE = Pattern.compile("ANA-[A-Z2-9]{6,12}");

	private final RateLimiter limiter;

	ReferenceAttemptGuard(RateLimiter limiter) {
		this.limiter = limiter;
	}

	/** Upper case without white space: the form every reference is stored and throttled under. */
	public static String normalize(String reference) {
		return reference == null ? "" : reference.strip().toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
	}

	/**
	 * Runs {@code action} with the phone it may use ({@code null} while the reference is locked). {@code userId}: the signed-in caller, or null.
	 * A malformed reference answers the same 404 as a wrong phone, without reaching the use case or creating a window.
	 */
	public <T> T attempt(String reference, UUID userId, String phone, Function<String, T> action) {
		var normalized = normalize(reference);
		if (!REFERENCE.matcher(normalized).matches()) {
			throw notFound();
		}
		var key = "ref:" + normalized;
		boolean locked = limiter.atLimit(OPERATION, key);
		if (locked && userId == null) {
			throw refused(key);
		}
		try {
			return action.apply(locked ? null : phone);
		} catch (NotFoundException e) {
			if (!NOT_FOUND_CODE.equals(e.code())) {
				throw e;   // e.g. an unknown receipt of an order the caller DID prove: not a guess
			}
			if (locked) {
				throw refused(key);
			}
			limiter.check(OPERATION, key);
			throw notFound();   // whatever was not found (reference, phone, account), the answer is identical
		}
	}

	private RateLimitExceededException refused(String key) {
		var decision = limiter.check(OPERATION, key);
		return new RateLimitExceededException(decision.retryAfter().isZero() ? Duration.ofSeconds(1) : decision.retryAfter());
	}

	public static NotFoundException notFound() {
		return NotFoundException.withCode(NOT_FOUND_CODE, "No reservation matches this reference and phone number.");
	}
}
