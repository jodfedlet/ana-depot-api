package com.anadepot.infra.delivery;

import com.anadepot.core.delivery.model.HaitiDepartment;
import com.anadepot.core.delivery.model.HaitiDivisions;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Properties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loads Haiti's administrative hierarchy ONCE, from the copy shipped in the jar ({@code geo/haiti/hierarchy.json}, provenance in {@code source.properties}); the API never fetches it at
 * run time. The file must match the SHA-256 recorded with it and the counts it declares: a missing, altered or truncated dataset stops the start-up instead of serving partial or
 * invented places. Update it with {@code dev/geo/update-haiti-divisions.sh}.
 */
@Configuration
class HaitiDivisionsConfig {

	static final String DATASET = "geo/haiti/hierarchy.json";
	static final String SOURCE = "geo/haiti/source.properties";

	@Bean
	HaitiDivisions haitiDivisions() {
		return load();
	}

	static HaitiDivisions load() {
		var source = new Properties();
		byte[] bytes;
		try {
			source.load(new StringReader(new String(read(SOURCE), StandardCharsets.UTF_8)));
			bytes = read(DATASET);
		} catch (IOException e) {
			throw new IllegalStateException("The Haiti administrative dataset cannot be read from the classpath (" + DATASET + ")", e);
		}
		var sha = sha256(bytes);
		if (!sha.equals(source.getProperty("sha256"))) {
			throw new IllegalStateException(DATASET + " does not match the SHA-256 recorded in " + SOURCE + ": re-import it with dev/geo/update-haiti-divisions.sh");
		}
		var departments = new ArrayList<HaitiDivisions.Department>();
		var communes = new ArrayList<HaitiDivisions.Commune>();
		var sections = new ArrayList<HaitiDivisions.Section>();
		for (JsonNode d : JsonMapper.builder().build().readTree(bytes).path("data")) {
			var depId = d.path("id").asString();
			var code = HaitiDepartment.byDatasetId(depId).orElseThrow(() -> new IllegalStateException("Unknown department " + depId + " in " + DATASET));
			departments.add(new HaitiDivisions.Department(depId, name(d), code));
			for (JsonNode c : d.path("commune")) {
				var communeId = c.path("id").asString();
				communes.add(new HaitiDivisions.Commune(communeId, depId, name(c)));
				for (JsonNode s : c.path("section")) {
					sections.add(new HaitiDivisions.Section(s.path("id").asString(), communeId, name(s)));
				}
			}
		}
		var divisions = new HaitiDivisions(new HaitiDivisions.Source(source.getProperty("name"), source.getProperty("url"), source.getProperty("license"),
				source.getProperty("attribution"), source.getProperty("revision"), source.getProperty("retrieved"), sha), departments, communes, sections);
		expect("departments", source, divisions.departments().size());
		expect("communes", source, divisions.communes().size());
		expect("sections", source, divisions.sections().size());
		return divisions;
	}

	/** The local (official, accented) spelling: "Gonaïves", not "Gonaives". */
	private static String name(JsonNode node) {
		return node.path("name").path("local").asString().strip();
	}

	private static void expect(String what, Properties source, int actual) {
		if (!String.valueOf(actual).equals(source.getProperty(what))) {
			throw new IllegalStateException(DATASET + " has " + actual + " " + what + ", " + SOURCE + " says " + source.getProperty(what));
		}
	}

	private static byte[] read(String path) throws IOException {
		try (InputStream in = HaitiDivisionsConfig.class.getClassLoader().getResourceAsStream(path)) {
			if (in == null) {
				throw new IOException("missing " + path);
			}
			return in.readAllBytes();
		}
	}

	private static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
