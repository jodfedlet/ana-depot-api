package com.anadepot.infra.settings;

import com.anadepot.core.settings.model.OrderTerms;
import com.anadepot.core.settings.service.OrderTermsService;
import com.anadepot.infra.security.Actors;
import java.time.Instant;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The order conditions (SETTINGS_MANAGE: Owner). Publishing sets the label every new order records as accepted and makes the backend REQUIRE acceptance; unpublishing means
 * customers are not asked and ordering is not blocked. The text itself is written by the business and linked here (or lives on /info/terms).
 */
@RestController
@RequestMapping("/api/v1/admin/settings/terms")
class AdminOrderTermsController {

	/** {@code source}: STORE (published here), CONFIGURATION (deployment default, replaceable here) or NONE. {@code storedVersion}: the optimistic version to send back (null = nothing stored here yet). */
	record TermsDto(String version, String url, boolean published, String source, Long storedVersion, Instant updatedAt) {
		static TermsDto of(OrderTerms t) {
			return new TermsDto(t.version(), t.url(), t.published(), t.source().name(), t.storedVersion(), t.updatedAt());
		}
	}

	record PublishRequest(String version, String url, Long storedVersion) {
	}

	private final OrderTermsService terms;

	AdminOrderTermsController(OrderTermsService terms) {
		this.terms = terms;
	}

	@GetMapping
	TermsDto get() {
		return TermsDto.of(terms.current());
	}

	@PutMapping
	TermsDto publish(@RequestBody PublishRequest body, Authentication authentication) {
		return TermsDto.of(terms.publish(body == null ? null : body.version(), body == null ? null : body.url(), body == null ? null : body.storedVersion(), Actors.staff(authentication)));
	}

	@DeleteMapping
	TermsDto unpublish(@RequestParam(required = false) Long storedVersion, Authentication authentication) {
		return TermsDto.of(terms.unpublish(storedVersion, Actors.staff(authentication)));
	}
}
