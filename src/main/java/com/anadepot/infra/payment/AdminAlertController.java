package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.StaffAlert;
import com.anadepot.core.payment.service.StaffAlertService;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.staff.model.Permission;
import com.anadepot.infra.security.Actors;
import com.anadepot.infra.security.StaffAuthoritiesConverter;
import com.anadepot.infra.web.PageResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The team's in-app notifications ({@code /api/v1/admin/alerts}). Any active staff member may call it, but only receives the alerts their permissions entitle them to
 * (reservation alerts for {@code RESERVATIONS}, payment alerts for {@code PAYMENTS_VERIFY}); an alert of another audience is never listed, counted or acknowledged.
 */
@RestController
@RequestMapping("/api/v1/admin/alerts")
class AdminAlertController {

	record AlertDto(UUID id, String type, UUID reservationId, UUID manualPaymentId, String reference, Instant createdAt, Instant acknowledgedAt) {
	}

	record Count(long open) {
	}

	record Acknowledged(int acknowledged) {
	}

	private final StaffAlertService alerts;

	AdminAlertController(StaffAlertService alerts) {
		this.alerts = alerts;
	}

	@GetMapping
	PageResponse<AlertDto> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size, @RequestParam(defaultValue = "true") boolean onlyOpen,
			Authentication authentication) {
		return PageResponse.of(alerts.list(audiences(authentication), onlyOpen, new PageRequest(page, size)), a -> new AlertDto(a.id(), a.type().name(), a.reservationId(), a.manualPaymentId(), a.reference(),
				a.createdAt(), a.acknowledgedAt()));
	}

	@GetMapping("/count")
	Count count(Authentication authentication) {
		return new Count(alerts.countOpen(audiences(authentication)));
	}

	@PostMapping("/{id}/acknowledge")
	Acknowledged acknowledge(@PathVariable UUID id, Authentication authentication) {
		alerts.acknowledge(id, audiences(authentication), Actors.staff(authentication).userId());
		return new Acknowledged(1);
	}

	@PostMapping("/acknowledge-all")
	Acknowledged acknowledgeAll(Authentication authentication) {
		return new Acknowledged(alerts.acknowledgeAll(audiences(authentication), Actors.staff(authentication).userId()));
	}

	private static List<StaffAlert.Audience> audiences(Authentication authentication) {
		var audiences = new ArrayList<StaffAlert.Audience>();
		var granted = authentication.getAuthorities().stream().map(a -> a.getAuthority()).toList();
		if (granted.contains(StaffAuthoritiesConverter.permission(Permission.RESERVATIONS))) {
			audiences.add(StaffAlert.Audience.RESERVATIONS);
		}
		if (granted.contains(StaffAuthoritiesConverter.permission(Permission.PAYMENTS_VERIFY))) {
			audiences.add(StaffAlert.Audience.PAYMENTS_VERIFY);
		}
		return audiences;
	}
}
