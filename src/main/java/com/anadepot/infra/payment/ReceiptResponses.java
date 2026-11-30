package com.anadepot.infra.payment;

import com.anadepot.core.payment.service.ManualPaymentService.ReceiptContent;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** How a receipt is delivered: only to an authorized caller, never cached, never sniffed, never rendered as a document of this origin. */
final class ReceiptResponses {

	private ReceiptResponses() {
	}

	static ResponseEntity<byte[]> of(ReceiptContent content) {
		var extension = switch (content.contentType()) {
			case "image/jpeg" -> "jpg";
			case "image/png" -> "png";
			case "image/webp" -> "webp";
			default -> "pdf";
		};
		return ResponseEntity.ok().contentType(MediaType.parseMediaType(content.contentType())).cacheControl(CacheControl.noStore())
				.header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename("receipt." + extension).build().toString())
				.header("X-Content-Type-Options", "nosniff").header("Content-Security-Policy", "default-src 'none'; sandbox").contentLength(content.bytes().length).body(content.bytes());
	}
}
