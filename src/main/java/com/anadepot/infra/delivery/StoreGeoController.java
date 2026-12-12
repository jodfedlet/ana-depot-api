package com.anadepot.infra.delivery;

import com.anadepot.core.delivery.model.HaitiDivisions;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;

/**
 * Haiti's departments, communes and communal sections for address forms, from the dataset shipped with the API: the identifiers clients send back are the ones the server checks.
 * Static reference data: cacheable for a day and revalidated by ETag (the dataset's SHA-256), so a form opens without downloading it again.
 */
@RestController
class StoreGeoController {

	private final HaitiDivisions divisions;
	private final Hierarchy hierarchy;

	StoreGeoController(HaitiDivisions divisions) {
		this.divisions = divisions;
		this.hierarchy = hierarchy(divisions);
	}

	record Section(String id, String name) {
	}

	record Commune(String id, String name, List<Section> sections) {
	}

	record Department(String id, String name, List<Commune> communes) {
	}

	record Source(String name, String url, String license, String attribution, String revision, String retrieved) {
	}

	/** Departments, communes and sections in the dataset's order; clients sort for display. */
	record Hierarchy(String country, Source source, List<Department> departments) {
	}

	@GetMapping("/api/v1/store/geo/haiti")
	ResponseEntity<Hierarchy> haiti(WebRequest request) {
		var etag = "\"" + divisions.source().sha256() + "\"";
		if (request.checkNotModified(etag)) {
			return null;
		}
		return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic()).eTag(etag).body(hierarchy);
	}

	private static Hierarchy hierarchy(HaitiDivisions d) {
		var s = d.source();
		return new Hierarchy("HT", new Source(s.name(), s.url(), s.license(), s.attribution(), s.revision(), s.retrieved()),
				d.departments().stream().map(dep -> new Department(dep.id(), dep.name(), d.communesOf(dep.id()).stream()
						.map(c -> new Commune(c.id(), c.name(), d.sectionsOf(c.id()).stream().map(x -> new Section(x.id(), x.name())).toList())).toList())).toList());
	}
}
