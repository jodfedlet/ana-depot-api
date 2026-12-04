package com.anadepot.core.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.core.payment.model.ReceiptFile;
import com.anadepot.core.shared.FieldValidationException;
import org.junit.jupiter.api.Test;

class ReceiptFileTest {

	static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0 };
	static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0 };
	static final byte[] PDF = "%PDF-1.7\n".getBytes();
	static final byte[] WEBP = { 'R', 'I', 'F', 'F', 1, 0, 0, 0, 'W', 'E', 'B', 'P', 'V' };

	static String problem(byte[] bytes, String type, long max) {
		return assertThatThrownBy(() -> ReceiptFile.of(bytes, type, max)).isInstanceOf(FieldValidationException.class).actual() instanceof FieldValidationException e
				? e.issues().getFirst().field() + ":" + e.issues().getFirst().code() : "none";
	}

	@Test
	void imagesAndPdfsAreAcceptedAndClassifiedFromTheirBytes() {
		assertThat(ReceiptFile.of(PNG, "image/png", 1000).extension()).isEqualTo("png");
		assertThat(ReceiptFile.of(JPEG, "image/jpeg", 1000).extension()).isEqualTo("jpg");
		assertThat(ReceiptFile.of(JPEG, "image/JPG", 1000).contentType()).isEqualTo("image/jpeg");
		assertThat(ReceiptFile.of(PDF, "application/pdf", 1000).extension()).isEqualTo("pdf");
		assertThat(ReceiptFile.of(PNG, "image/png", 1000).sha256()).hasSize(64);
	}

	@Test
	void emptyOversizedAndUnsupportedFilesAreRefusedWithAFieldCode() {
		assertThat(problem(new byte[0], "image/png", 1000)).isEqualTo("file:required");
		assertThat(problem(null, "image/png", 1000)).isEqualTo("file:required");
		assertThat(problem(PNG, "image/png", 5)).isEqualTo("file:too_large");
		assertThat(problem("hello".getBytes(), "text/plain", 1000)).isEqualTo("file:unsupported_type");
		assertThat(problem("<html><script>alert(1)</script>".getBytes(), "text/html", 1000)).isEqualTo("file:unsupported_type");
		assertThat(problem(PNG, "image/gif", 1000)).isEqualTo("file:unsupported_type");
		assertThat(problem(PNG, null, 1000)).isEqualTo("file:unsupported_type");
	}

	@Test
	void webpIsRefusedByItsContent_whateverItIsDeclaredAs() {
		assertThat(problem(WEBP, "image/webp", 1000)).isEqualTo("file:unsupported_type");
		assertThat(problem(WEBP, "image/png", 1000)).isEqualTo("file:unsupported_type");        // renamed to a PNG
		assertThat(problem(WEBP, "image/jpeg", 1000)).isEqualTo("file:unsupported_type");
		assertThat(problem(WEBP, "application/pdf", 1000)).isEqualTo("file:unsupported_type");
		assertThat(problem(PNG, "image/webp", 1000)).isEqualTo("file:unsupported_type");
		assertThat(ReceiptFile.extensionOf("image/webp")).isEqualTo("webp");                    // receipts stored earlier keep their file name
	}

	@Test
	void aFileWhoseBytesAreNotWhatItClaimsIsRefused() {
		assertThat(problem("<html><script>alert(1)</script>".getBytes(), "image/png", 1000)).isEqualTo("file:content_mismatch");   // a renamed web page
		assertThat(problem(PNG, "image/jpeg", 1000)).isEqualTo("file:content_mismatch");
		assertThat(problem(new byte[] { 'M', 'Z', 0, 0, 0 }, "application/pdf", 1000)).isEqualTo("file:content_mismatch");           // a renamed executable
	}
}
