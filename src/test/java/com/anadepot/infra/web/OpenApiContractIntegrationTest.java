package com.anadepot.infra.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.infra.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The OpenAPI document of the REAL controllers, and its agreement with the written contract (docs/api.md).
 *
 * <p>The document is OFF in every deployed profile and {@code /v3/api-docs} is denied by security (SecurityIntegrationTest); nothing here changes that.
 * This test turns springdoc on in its OWN context and reads the generator through the web layer without the security filter chain: it documents, it does
 * not authorize. It writes {@code target/openapi/openapi.json}, which the web repository's contract check (../ana-depot-web, npm run test:contract)
 * compares with what the browser client calls and expects, and with live answers of the running API.
 *
 * <p>Both directions are checked against the "Endpoint index (checked)" section of docs/api.md: every operation listed there is served, and every
 * {@code /api/v1} operation the application serves is listed there exactly as the controllers map it.
 */
// use-fqn: several controllers declare a nested record with the same simple name (for example `Detail`); by simple name the generator would merge them into ONE schema
@TestPropertySource(properties = { "springdoc.api-docs.enabled=true", "springdoc.use-fqn=true" })
class OpenApiContractIntegrationTest extends AbstractIntegrationTest {

	private static final Pattern DOC_ROW = Pattern.compile("^\\|\\s*`(GET|POST|PUT|PATCH|DELETE) (/api/v1/[^`\\s]*)`", Pattern.MULTILINE);

	@Autowired
	private WebApplicationContext context;

	@Autowired
	private ObjectMapper json;

	@Test
	void theGeneratedDocumentAndTheWrittenContractListTheSameEndpoints() throws Exception {
		var mvc = MockMvcBuilders.webAppContextSetup(context).build();
		var body = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		var out = Path.of("target", "openapi", "openapi.json");
		Files.createDirectories(out.getParent());
		Files.writeString(out, body);

		var spec = json.readTree(body);
		var served = new TreeSet<String>();
		spec.path("paths").properties().forEach(path -> {
			if (!path.getKey().startsWith("/api/v1/")) {
				return;
			}
			path.getValue().properties().forEach(op -> served.add(op.getKey().toUpperCase(Locale.ROOT) + " " + normalize(path.getKey())));
		});
		var documented = documented();

		assertThat(served).as("operations in the generated OpenAPI document").isNotEmpty();
		assertThat(difference(documented, served)).as("listed in the endpoint index of docs/api.md but not served by any controller").isEmpty();
		assertThat(difference(served, documented)).as("served by a controller but missing from the endpoint index of docs/api.md").isEmpty();
		assertThat(schemasWithoutProperties(spec)).as("response/request schemas the generator could not describe").isEmpty();
	}

	private static Set<String> documented() throws Exception {
		var doc = Files.readString(Path.of("docs", "api.md"));
		var start = doc.indexOf("<!-- endpoint-index:start -->");
		var end = doc.indexOf("<!-- endpoint-index:end -->");
		assertThat(start).as("docs/api.md has its checked endpoint index").isNotNegative();
		assertThat(end).isGreaterThan(start);
		var text = doc.substring(start, end);
		var result = new TreeSet<String>();
		var m = DOC_ROW.matcher(text);
		while (m.find()) {
			result.add(m.group(1) + " " + normalize(m.group(2)));
		}
		return result;
	}

	/** Path variables compare by position, not by name ({@code {idOrSlug}} = {@code {id}}); a query string in the table is not part of the path. */
	private static String normalize(String path) {
		var p = path.replaceAll("\\?.*$", "").replaceAll("\\{[^}]+}", "{}");
		return p.length() > 1 && p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
	}

	private static Set<String> difference(Set<String> a, Set<String> b) {
		var d = new TreeSet<>(a);
		d.removeAll(b);
		return d;
	}

	private static Set<String> schemasWithoutProperties(JsonNode spec) {
		var empty = new TreeSet<String>();
		spec.path("components").path("schemas").properties().forEach(s -> {
			var node = s.getValue();
			var described = node.has("properties") || node.has("enum") || node.has("oneOf") || node.has("allOf") || node.has("anyOf") || node.has("items")
					|| node.has("additionalProperties") || (node.has("type") && !"object".equals(node.path("type").asString()));
			if (!described) {
				empty.add(s.getKey());
			}
		});
		return empty;
	}
}
