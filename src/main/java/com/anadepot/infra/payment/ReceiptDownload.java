package com.anadepot.infra.payment;

import com.anadepot.core.payment.service.ManualPaymentService.ReceiptLink;
import java.time.Instant;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

/** A short-lived link to one receipt, handed only to a caller who passed the ownership or staff check. Never cached; the URL is a temporary secret and is never logged. */
record ReceiptDownload(String url, String contentType, Instant expiresAt) {

	static ResponseEntity<ReceiptDownload> response(ReceiptLink link) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ReceiptDownload(link.url(), link.contentType(), link.expiresAt()));
	}

	@Override
	public String toString() {
		return "ReceiptDownload[" + contentType + ", expiresAt=" + expiresAt + "]";
	}
}
