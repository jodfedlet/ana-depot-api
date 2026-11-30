package com.anadepot.infra.storage;

import com.anadepot.core.payment.repository.ReceiptStorage;
import com.anadepot.core.shared.DomainRuleViolation;
import java.util.Optional;

/** {@link ReceiptStorage} over an S3-compatible bucket; a null delegate is the fail-closed "not configured" store. Only put / read / delete are exposed: no public URL, no presigned GET. */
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
	public Optional<byte[]> read(String objectKey) {
		return require().read(objectKey);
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
