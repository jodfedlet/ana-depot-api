package com.anadepot.infra.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.core.catalog.repository.ObjectStorage;
import com.anadepot.infra.ApiTestSupport;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * OPT-IN, against the REAL Cloudflare R2 bucket named by the environment (skipped unless {@code R2_TEST_ENABLED=true}; same variables as {@link R2RealIntegrationTest}).
 * The whole staff image flow exactly as the browser runs it: real security chain and use cases on a throwaway PostgreSQL, a ticket from the API, a PUT of the file
 * to the presigned URL with ONLY the ticket's headers (as {@code putWithXhr} does), completion, the image attached to the product, and the published copy served
 * from the public base URL. PNG, JPEG and WebP (lossy and lossless) each go through it. Every image is deleted again through the API.
 *
 * <pre>
 * R2_TEST_ENABLED=true R2_ACCOUNT_ID=... R2_BUCKET_NAME=... R2_ACCESS_KEY_ID=... R2_SECRET_ACCESS_KEY=... R2_PUBLIC_BASE_URL=https://... \
 *   mvn test -Dtest=R2RealUploadFlowIntegrationTest
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "R2_TEST_ENABLED", matches = "true")
class R2RealUploadFlowIntegrationTest extends ApiTestSupport {

	static final JsonMapper JSON = JsonMapper.builder().build();
	static final HttpClient HTTP = HttpClient.newHttpClient();
	/** 24 x 16, made with libwebp: a lossy (VP8) and a lossless (VP8L) file, the two encodings browsers and phones produce. */
	static final byte[] WEBP_LOSSY = Base64.getDecoder().decode(
			"UklGRnYAAABXRUJQVlA4IGoAAACwAwCdASoYABAAPm0uk0WkIqGYBABABsS2AE6ZQjubyUAwguLtAAD+/GtPC42BkoVPbwjea0NH/wWWS5Wqp2jZbbvuid/l/45uSkS6NfQl/zXYPp/wj8vkArpEBYfe9Jtlf0HfjK9v7yAA");
	static final byte[] WEBP_LOSSLESS = Base64.getDecoder().decode("UklGRjoAAABXRUJQVlA4TC0AAAAvF8ADAAmAIAb8D5uI6H9qARCE/20TEf1PgUjbpg7u3/Hg4SgMXkwAVQ/UfwIA");

	@DynamicPropertySource
	static void realR2(DynamicPropertyRegistry registry) {
		var account = System.getenv("R2_ACCOUNT_ID");
		registry.add("ana.storage.r2.account-id", () -> account);
		registry.add("ana.storage.r2.endpoint", () -> System.getenv().getOrDefault("R2_ENDPOINT", "https://" + account + ".r2.cloudflarestorage.com"));
		registry.add("ana.storage.r2.bucket-name", () -> System.getenv("R2_BUCKET_NAME"));
		registry.add("ana.storage.r2.access-key-id", () -> System.getenv("R2_ACCESS_KEY_ID"));
		registry.add("ana.storage.r2.secret-access-key", () -> System.getenv("R2_SECRET_ACCESS_KEY"));
		registry.add("ana.storage.r2.public-base-url", () -> System.getenv("R2_PUBLIC_BASE_URL"));
	}

	@Autowired ObjectStorage storage;

	static byte[] encoded(String format) throws Exception {
		var image = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
		for (int x = 0; x < 40; x++) {
			for (int y = 0; y < 30; y++) {
				image.setRGB(x, y, (x * 6) << 16 | (y * 8) << 8 | 90);
			}
		}
		var out = new ByteArrayOutputStream();
		ImageIO.write(image, format, out);
		return out.toByteArray();
	}

	private JsonNode ticket(String productId, String bearer, String contentType, long size) throws Exception {
		var result = post("/api/v1/admin/products/" + productId + "/images/uploads", Map.of("contentType", contentType, "sizeBytes", size), bearer, "k-" + UUID.randomUUID())
				.andExpect(status().isCreated()).andReturn();
		return JSON.readTree(result.getResponse().getContentAsString());
	}

	/** The browser's PUT: the ticket's URL and method, the ticket's headers and nothing else (Content-Length comes from the body). Returns status and body. */
	private static HttpResponse<String> putFile(JsonNode ticket, byte[] body, String overrideContentType) throws Exception {
		var upload = ticket.get("upload");
		var request = HttpRequest.newBuilder(URI.create(upload.get("url").asString())).method(upload.get("method").asString(), HttpRequest.BodyPublishers.ofByteArray(body));
		upload.get("headers").properties().forEach(e -> request.header(e.getKey(), overrideContentType != null && e.getKey().equalsIgnoreCase("Content-Type") ? overrideContentType : e.getValue().asString()));
		return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private void uploadsAndIsPublished(String contentType, byte[] file) throws Exception {
		var product = stockedMattress(1);
		var staff = newStaffToken();
		var pid = product.id().toString();
		var t = ticket(pid, staff, contentType, file.length);
		var upload = t.get("upload");
		assertThat(upload.get("url").asString()).contains("X-Amz-SignedHeaders=content-length%3Bcontent-type%3Bhost").contains("%2Fauto%2Fs3%2Faws4_request");
		assertThat(upload.get("headers").properties()).extracting(Map.Entry::getKey).containsExactly("Content-Type");

		var put = putFile(t, file, null);
		assertThat(put.statusCode()).as("R2 answered: %s", put.body()).isEqualTo(200);

		var done = JSON.readTree(post("/api/v1/admin/products/" + pid + "/images/uploads/" + t.get("uploadId").asString() + "/complete", Map.of(), staff, null)
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		var imageId = done.get("id").asString();
		var url = done.get("url").asString();
		try {
			assertThat(url).startsWith(System.getenv("R2_PUBLIC_BASE_URL").replaceAll("/+$", "") + "/product-images/" + pid + "/").endsWith(".jpg");
			get("/api/v1/admin/products/" + pid + "/images", staff).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].id").value(imageId));
			get("/api/v1/products/" + pid, null).andExpect(status().isOk()).andExpect(jsonPath("$.images[0].url").value(url));

			// what a visitor's <img> loads: the re-encoded copy on the public domain
			var served = HTTP.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
			assertThat(served.statusCode()).isEqualTo(200);
			assertThat(served.headers().firstValue("content-type")).hasValue("image/jpeg");
			assertThat(ImageIO.read(new java.io.ByteArrayInputStream(served.body()))).as("a decodable JPEG").isNotNull();
			// the client-writable staging object is gone (SEC-006)
			var stagingKey = URI.create(upload.get("url").asString()).getPath().replaceFirst("^/" + System.getenv("R2_BUCKET_NAME") + "/", "");
			assertThat(storage.inspect(stagingKey, 4)).isEmpty();
		} finally {
			send(MockMvcRequestBuilders.delete("/api/v1/admin/products/" + pid + "/images/" + imageId), staff).andExpect(status().isNoContent());
		}
	}

	@Test
	void png() throws Exception {
		uploadsAndIsPublished("image/png", encoded("png"));
	}

	@Test
	void jpeg() throws Exception {
		uploadsAndIsPublished("image/jpeg", encoded("jpeg"));
	}

	@Test
	void webpLossy() throws Exception {
		uploadsAndIsPublished("image/webp", WEBP_LOSSY);
	}

	@Test
	void webpLossless() throws Exception {
		uploadsAndIsPublished("image/webp", WEBP_LOSSLESS);
	}

	@Test
	void theSignatureStillProtectsTypeAndSize_andTheTicketStillRefusesBadRequests() throws Exception {
		var product = stockedMattress(1);
		var staff = newStaffToken();
		var pid = product.id().toString();
		var png = encoded("png");

		var otherType = putFile(ticket(pid, staff, "image/png", png.length), png, "image/jpeg");
		assertThat(otherType.statusCode()).isEqualTo(403);
		assertThat(otherType.body()).contains("<Code>SignatureDoesNotMatch</Code>");

		var bigger = putFile(ticket(pid, staff, "image/png", png.length - 1), png, null);
		assertThat(bigger.statusCode()).isEqualTo(403);
		assertThat(bigger.body()).contains("<Code>SignatureDoesNotMatch</Code>");

		var base = "/api/v1/admin/products/" + pid + "/images/uploads";
		post(base, Map.of("contentType", "image/gif", "sizeBytes", 100), staff, null).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("upload_type_not_allowed"));
		post(base, Map.of("contentType", "image/png", "sizeBytes", 50_000_000), staff, null).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("upload_too_large"));
		post(base, Map.of("contentType", "image/png", "sizeBytes", 100), null, null).andExpect(status().isUnauthorized());
		post(base, Map.of("contentType", "image/png", "sizeBytes", 100), token(UUID.randomUUID()), null).andExpect(status().isForbidden());
		get("/api/v1/admin/products/" + pid + "/images", staff).andExpect(jsonPath("$.items.length()").value(0));
	}
}
