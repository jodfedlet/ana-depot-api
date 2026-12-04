package com.anadepot.core.payment.model;

import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * What a receipt upload is allowed to be: a JPEG or PNG image or a PDF, not empty, not above the configured size, and a body whose first bytes ARE what the declared type says
 * (a renamed executable or HTML page is refused). The type that is stored is the one detected from the bytes, never the one the client claims. WebP is not accepted, whatever it is
 * declared as; receipts stored as WebP before that rule stay readable.
 */
public record ReceiptFile(byte[] bytes, String contentType, String extension, String sha256) {

	/** Validates and classifies. Field {@code file}: {@code required}, {@code too_large}, {@code unsupported_type}, {@code content_mismatch}. */
	public static ReceiptFile of(byte[] bytes, String declaredContentType, long maxBytes) {
		var declared = declaredType(declaredContentType, bytes == null ? 0 : bytes.length, maxBytes);
		var detected = detect(bytes);
		if ("image/webp".equals(detected)) {   // the content decides, not the name or the declared type
			throw new FieldValidationException(List.of(new FieldIssue("file", "unsupported_type")));
		}
		if (detected == null || !detected.equals(declared)) {
			throw new FieldValidationException(List.of(new FieldIssue("file", "content_mismatch")));
		}
		return new ReceiptFile(bytes, detected, extensionOf(detected), sha256(bytes));
	}

	/** The checks that need no bytes (used before an upload is authorized, and again on what arrived): the normalized type. */
	public static String declaredType(String declaredContentType, long size, long maxBytes) {
		if (size < 1) {
			throw new FieldValidationException(List.of(new FieldIssue("file", "required")));
		}
		if (size > maxBytes) {
			throw new FieldValidationException(List.of(new FieldIssue("file", "too_large")));
		}
		var declared = declaredContentType == null ? "" : declaredContentType.strip().toLowerCase(java.util.Locale.ROOT);
		if (declared.equals("image/jpg")) {
			declared = "image/jpeg";
		}
		if (!List.of("image/jpeg", "image/png", "application/pdf").contains(declared)) {
			throw new FieldValidationException(List.of(new FieldIssue("file", "unsupported_type")));
		}
		return declared;
	}

	/** Also names the download of a receipt stored before WebP was refused. */
	public static String extensionOf(String contentType) {
		return switch (contentType) {
			case "image/jpeg" -> "jpg";
			case "image/png" -> "png";
			case "image/webp" -> "webp";
			default -> "pdf";
		};
	}

	static String detect(byte[] b) {
		if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
			return "image/jpeg";
		}
		if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G' && b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A) {
			return "image/png";
		}
		if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
			return "image/webp";
		}
		if (b.length >= 5 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F' && b[4] == '-') {
			return "application/pdf";
		}
		return null;
	}

	private static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public String toString() {
		return "ReceiptFile[" + contentType + ", " + bytes.length + " bytes]";
	}
}
