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

	// SEC-002 regression: a 20000x20000 PNG of a few hundred bytes used to be decoded in full (1.6 GB of pixels) and stopped the JVM.
	@Test
	void aDecompressionBombIsRefusedFromItsHeaderWithoutBeingDecoded() throws Exception {
		var bomb = pngHeaderOnly(20_000, 20_000);
		assertThat(bomb.length).isLessThan(1_000);
		var store = new MemoryStore();
		store.put("staging/bomb.png", bomb, "image/png");
		var result = new ImageIoSanitizer(store).sanitize("staging/bomb.png", "product-images/p/out.jpg", 5_000_000);
		assertThat(result.problem()).isEqualTo("upload_dimensions");
		assertThat(store.read("product-images/p/out.jpg")).isEmpty();
		// one edge within bounds but too many pixels overall
		store.put("staging/wide.png", pngHeaderOnly(7_999, 7_999), "image/png");
		assertThat(new ImageIoSanitizer(store).sanitize("staging/wide.png", "product-images/p/w.jpg", 5_000_000).problem()).isEqualTo("upload_dimensions");
	}

	// Regression (2026-12-12): the upload contract accepts image/webp, but the JDK has no WebP reader, so every WebP upload was rejected at completion as
	// upload_malformed after a successful PUT. A 24 x 16 lossy (VP8) and lossless (VP8L) file made with libwebp: both become a clean JPEG of the same size.
	@Test
	void aWebpPhotoLossyOrLosslessIsDecodedAndStoredAsJpeg() throws Exception {
		var lossy = java.util.Base64.getDecoder().decode(
				"UklGRnYAAABXRUJQVlA4IGoAAACwAwCdASoYABAAPm0uk0WkIqGYBABABsS2AE6ZQjubyUAwguLtAAD+/GtPC42BkoVPbwjea0NH/wWWS5Wqp2jZbbvuid/l/45uSkS6NfQl/zXYPp/wj8vkArpEBYfe9Jtlf0HfjK9v7yAA");
		var lossless = java.util.Base64.getDecoder().decode("UklGRjoAAABXRUJQVlA4TC0AAAAvF8ADAAmAIAb8D5uI6H9qARCE/20TEf1PgUjbpg7u3/Hg4SgMXkwAVQ/UfwIA");
		for (var webp : java.util.List.of(lossy, lossless)) {
			var store = new MemoryStore();
			store.put("staging/a.webp", webp, "image/webp");
			var result = new ImageIoSanitizer(store).sanitize("staging/a.webp", "product-images/p/a.jpg", 5_000_000);
			assertThat(result.problem()).isNull();
			assertThat(result.contentType()).isEqualTo("image/jpeg");
			var stored = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(store.read("product-images/p/a.jpg").orElseThrow()));
			assertThat(stored.getWidth()).isEqualTo(24);
			assertThat(stored.getHeight()).isEqualTo(16);
		}
	}

	// SEC-002 holds for WebP too: a lossless header declaring 16 000 x 16 000 pixels, followed by no image data, is refused from the header alone.
	@Test
	void aWebpDecompressionBombIsRefusedFromItsHeader() throws Exception {
		int bits = (16_000 - 1) | ((16_000 - 1) << 14);           // VP8L: 14-bit width-1, 14-bit height-1, no alpha, version 0
		var vp8l = new byte[64];                                   // the header, then zeros: no image data worth decoding
		vp8l[0] = 0x2f;
		vp8l[1] = (byte) bits;
		vp8l[2] = (byte) (bits >>> 8);
		vp8l[3] = (byte) (bits >>> 16);
		vp8l[4] = (byte) (bits >>> 24);
		var out = new ByteArrayOutputStream();
		out.writeBytes("RIFF".getBytes(StandardCharsets.US_ASCII));
		out.writeBytes(le32(4 + 8 + vp8l.length));
		out.writeBytes("WEBPVP8L".getBytes(StandardCharsets.US_ASCII));
		out.writeBytes(le32(vp8l.length));
		out.writeBytes(vp8l);
		var store = new MemoryStore();
		store.put("staging/bomb.webp", out.toByteArray(), "image/webp");
		var result = new ImageIoSanitizer(store).sanitize("staging/bomb.webp", "product-images/p/bomb.jpg", 5_000_000);
		assertThat(result.problem()).isEqualTo("upload_dimensions");
		assertThat(store.read("product-images/p/bomb.jpg")).isEmpty();
	}

	private static byte[] le32(int v) {
		return new byte[] { (byte) v, (byte) (v >>> 8), (byte) (v >>> 16), (byte) (v >>> 24) };
	}

	@Test
	void aLargeLegitimatePhotoIsStillAcceptedAndStoredAtMostAtTheStoredEdge() throws Exception {
		var photo = new BufferedImage(4_000, 3_000, BufferedImage.TYPE_INT_RGB);
		var store = new MemoryStore();
		store.put("staging/photo.jpg", ImageIoSanitizer.writeJpeg(photo), "image/jpeg");
		var result = new ImageIoSanitizer(store).sanitize("staging/photo.jpg", "product-images/p/photo.jpg", 20_000_000);
		assertThat(result.ok()).isTrue();
		var stored = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(store.read("product-images/p/photo.jpg").orElseThrow()));
		assertThat(Math.max(stored.getWidth(), stored.getHeight())).isLessThanOrEqualTo(ImageIoSanitizer.MAX_STORED_EDGE);
		assertThat(Math.max(stored.getWidth(), stored.getHeight())).isGreaterThan(ImageIoSanitizer.MAX_STORED_EDGE / 2);
	}

	@Test
	void onlyJpegAndPngAreDecoded() throws Exception {
		var out = new ByteArrayOutputStream();
		javax.imageio.ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "gif", out);
		var store = new MemoryStore();
		store.put("staging/a.gif", out.toByteArray(), "image/jpeg");   // the declared type is the client's claim, never trusted
		assertThat(new ImageIoSanitizer(store).sanitize("staging/a.gif", "product-images/p/a.jpg", 5_000_000).problem()).isEqualTo("upload_malformed");
	}

	// SEC-006 regression: the published object is a NEW key written by the server; the uploaded (client-writable) key is left untouched by sanitize.
	@Test
	void theCleanImageIsWrittenToTheTargetKeyNotOverTheUploadedObject() throws Exception {
		var store = new MemoryStore();
		var upload = ImageIoSanitizer.writeJpeg(new BufferedImage(20, 10, BufferedImage.TYPE_INT_RGB));
		store.put("staging/u.jpg", upload, "image/jpeg");
		assertThat(new ImageIoSanitizer(store).sanitize("staging/u.jpg", "product-images/p/final.jpg", 5_000_000).ok()).isTrue();
		assertThat(store.read("product-images/p/final.jpg")).isPresent();
		assertThat(store.read("staging/u.jpg")).contains(upload);
		assertThat(new ImageIoSanitizer(store).sanitize("staging/u.jpg", "../escape.jpg", 5_000_000).problem()).isEqualTo("upload_path_invalid");
	}

	/** A PNG whose IHDR claims {@code width x height} (1-bit grey), followed by a tiny IDAT and IEND: what a decompression bomb looks like from the outside. */
	private static byte[] pngHeaderOnly(int width, int height) throws Exception {
		var out = new ByteArrayOutputStream();
		out.write(new byte[] { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n' });
		var ihdr = java.nio.ByteBuffer.allocate(13).putInt(width).putInt(height).put((byte) 1).put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0).array();
		chunk(out, "IHDR", ihdr);
		var deflater = new java.util.zip.Deflater(9);
		deflater.setInput(new byte[64 * 1024]);
		deflater.finish();
		var buf = new byte[4096];
		int n = deflater.deflate(buf);
		chunk(out, "IDAT", Arrays.copyOf(buf, n));
		chunk(out, "IEND", new byte[0]);
		return out.toByteArray();
	}

	private static void chunk(ByteArrayOutputStream out, String type, byte[] data) throws Exception {
		var t = type.getBytes(StandardCharsets.US_ASCII);
		out.write(java.nio.ByteBuffer.allocate(4).putInt(data.length).array());
		out.write(t);
		out.write(data);
		var crc = new java.util.zip.CRC32();
		crc.update(t);
		crc.update(data);
		out.write(java.nio.ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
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
