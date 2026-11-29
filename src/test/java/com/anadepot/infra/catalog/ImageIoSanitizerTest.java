package com.anadepot.infra.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.catalog.repository.ObjectStorage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;

/** The stored image is a re-encoded JPEG. Camera metadata, including a GPS marker, does not survive. */
class ImageIoSanitizerTest {

	@Test
	void aJpegWithAGpsMarkerIsReencodedWithoutThatMarker() throws Exception {
		var image = new BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB);
		var clean = ImageIoSanitizer.writeJpeg(image);
		var marked = withApp1(clean, "GPSLatitudeSECRET-MAKE-MODEL");
		assertThat(new String(marked, StandardCharsets.ISO_8859_1)).contains("GPSLatitudeSECRET");
		var store = new MemoryStore();
		store.put("product-images/p/a.jpg", marked, "image/jpeg");

		var result = new ImageIoSanitizer(store).sanitize("product-images/p/a.jpg", 5_000_000);

		assertThat(result.ok()).isTrue();
		assertThat(result.contentType()).isEqualTo("image/jpeg");
		var stored = store.read("product-images/p/a.jpg").orElseThrow();
		assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("GPSLatitudeSECRET");
		assertThat(stored[0]).isEqualTo((byte) 0xFF);
		assertThat(stored[1]).isEqualTo((byte) 0xD8);
	}

	@Test
	void garbageAPathAndAnAbsurdClaimAreRejected() {
		var store = new MemoryStore();
		store.put("ok.jpg", "not-an-image".getBytes(StandardCharsets.UTF_8), "image/jpeg");
		var sanitizer = new ImageIoSanitizer(store);
		assertThat(sanitizer.sanitize("ok.jpg", 5_000_000).problem()).isEqualTo("upload_malformed");
		assertThat(sanitizer.sanitize("../etc/passwd", 5_000_000).problem()).isEqualTo("upload_path_invalid");
		assertThat(sanitizer.sanitize("missing.jpg", 5_000_000).problem()).isEqualTo("upload_missing");
	}

	private static byte[] withApp1(byte[] jpeg, String text) throws Exception {
		var payload = text.getBytes(StandardCharsets.ISO_8859_1);
		int length = payload.length + 2;
		var out = new ByteArrayOutputStream();
		out.write(jpeg, 0, 2);
		out.write(0xFF);
		out.write(0xE1);
		out.write((length >> 8) & 0xFF);
		out.write(length & 0xFF);
		out.write(payload);
		out.write(jpeg, 2, jpeg.length - 2);
		return out.toByteArray();
	}

	private static final class MemoryStore implements ObjectStorage {
		private final Map<String, byte[]> bodies = new ConcurrentHashMap<>();
		private final Map<String, String> types = new ConcurrentHashMap<>();

		public PresignedUpload presignPut(String objectKey, String contentType, long maxBytes, Duration ttl) {
			throw new UnsupportedOperationException();
		}

		public Optional<StoredObject> inspect(String objectKey, int headBytes) {
			var body = bodies.get(objectKey);
			if (body == null) {
				return Optional.empty();
			}
			return Optional.of(new StoredObject(body.length, types.get(objectKey), Arrays.copyOf(body, Math.min(headBytes, body.length))));
		}

		public Optional<byte[]> read(String objectKey) {
			return Optional.ofNullable(bodies.get(objectKey));
		}

		public void put(String objectKey, byte[] body, String contentType) {
			bodies.put(objectKey, body);
			types.put(objectKey, contentType);
		}

		public void delete(String objectKey) {
			bodies.remove(objectKey);
		}

		public String publicUrl(String objectKey) {
			return "https://cdn.test/" + objectKey;
		}
	}
}
