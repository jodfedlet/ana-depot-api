package com.anadepot.infra.storage;

import com.anadepot.core.payment.repository.ReceiptStorage;
import com.anadepot.core.shared.DomainRuleViolation;
import java.time.Duration;
import java.util.Optional;

/** {@link ReceiptStorage} over a PRIVATE S3-compatible bucket; a null delegate is the fail-closed "not configured" store. No public URL: only short-lived presigned downloads. */
public class ObjectStorageReceiptStorage implements ReceiptStorage, AutoCloseable {

	private final R2ObjectStorage delegate;

	public ObjectStorageReceiptStorage(R2ObjectStorage delegate) {
		this.delegate = delegate;
	}

	@Override
	public boolean configured() {
		return delegate != null;
	}

	@Override
	public void put(String objectKey, byte[] body, String contentType) {
		require().put(objectKey, body, contentType);
	}

	@Override
	public Optional<PresignedDownload> presignDownload(String objectKey, String contentType, String fileName, Duration ttl) {
		var store = require();
		return store.inspect(objectKey, 1).map(found -> store.presignGet(objectKey, contentType, fileName, ttl));
	}

	@Override
	public void delete(String objectKey) {
		require().delete(objectKey);
	}

	private R2ObjectStorage require() {
		if (delegate == null) {
			throw new DomainRuleViolation("storage_not_configured", "Receipt storage is not configured");
		}
		return delegate;
	}

	@Override
	public void close() {
		if (delegate != null) {
			delegate.close();
		}
	}
}
