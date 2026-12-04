package com.anadepot.infra.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** The stored image is a re-encoded JPEG. Camera metadata, including a GPS marker, does not survive. */
class ImageIoSanitizerTest {

	@Test
	void aJpegWithAGpsMarkerIsReencodedWithoutThatMarker() throws Exception {
		var image = new BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB);
		var clean = ImageIoSanitizer.writeJpeg(image);
		var marked = withApp1(clean, "GPSLatitudeSECRET-MAKE-MODEL");
		assertThat(new String(marked, StandardCharsets.ISO_8859_1)).contains("GPSLatitudeSECRET");
		var result = new ImageIoSanitizer().sanitize(marked, 5_000_000);

		assertThat(result.ok()).isTrue();
		assertThat(result.contentType()).isEqualTo("image/jpeg");
		var stored = result.body();
		assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("GPSLatitudeSECRET");
		assertThat(stored[0]).isEqualTo((byte) 0xFF);
		assertThat(stored[1]).isEqualTo((byte) 0xD8);
	}

	@Test
	void garbageNothingAndAnAbsurdClaimAreRejected() throws Exception {
		var sanitizer = new ImageIoSanitizer();
		assertThat(sanitizer.sanitize("not-an-image".getBytes(StandardCharsets.UTF_8), 5_000_000).problem()).isEqualTo("upload_malformed");
		assertThat(sanitizer.sanitize(new byte[0], 5_000_000).problem()).isEqualTo("upload_missing");
		var clean = ImageIoSanitizer.writeJpeg(new BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB));
		assertThat(sanitizer.sanitize(clean, 10).problem()).isEqualTo("upload_too_large");
		var wide = ImageIoSanitizer.writeJpeg(new BufferedImage(ImageIoSanitizer.MAX_SOURCE_EDGE + 1, 2, BufferedImage.TYPE_INT_RGB));
		assertThat(sanitizer.sanitize(wide, 5_000_000).problem()).isEqualTo("upload_dimensions");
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
}
