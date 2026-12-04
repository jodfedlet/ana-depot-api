package com.anadepot.infra.storage;

import com.anadepot.core.catalog.service.UploadService;
import com.anadepot.core.payment.service.ManualPaymentService;
import java.util.function.IntSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Periodically expires abandoned uploads and deletes temporary objects from private storage (an upload never leaves a temporary file for long). Safe on every instance. */
@Component
class UploadCleanupScheduler {

	private static final Logger log = LoggerFactory.getLogger(UploadCleanupScheduler.class);

	private final UploadService uploads;
	private final ManualPaymentService receipts;

	UploadCleanupScheduler(UploadService uploads, ManualPaymentService receipts) {
		this.uploads = uploads;
		this.receipts = receipts;
	}

	@Scheduled(initialDelayString = "PT2M", fixedDelayString = "${ana.upload.cleanup-interval:PT15M}")
	void run() {
		clean("product image", uploads::expireAbandoned);
		clean("receipt", receipts::expireAbandonedUploads);
	}

	private static void clean(String what, IntSupplier cleanup) {
		try {
			int expired = cleanup.getAsInt();
			if (expired > 0) {
				log.info("Expired {} abandoned {} upload(s)", expired, what);
			}
		} catch (RuntimeException e) {
			log.warn("Abandoned {} upload cleanup failed ({}); it is retried at the next interval", what, e.getClass().getSimpleName());
		}
	}
}
