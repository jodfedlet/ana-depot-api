package com.anadepot.infra.storage;

import com.anadepot.core.catalog.repository.ObjectStorage;
import com.anadepot.core.catalog.repository.StagingStorage;
import com.anadepot.core.shared.DomainRuleViolation;
import java.time.Duration;
import java.util.Optional;

/** {@link StagingStorage} over a PRIVATE S3-compatible bucket; a null delegate is the fail-closed "not configured" store. */
public class ObjectStorageStagingStorage implements StagingStorage, AutoCloseable {

	private final R2ObjectStorage delegate;

	public ObjectStorageStagingStorage(R2ObjectStorage delegate) {
		this.delegate = delegate;
	}

	@Override
	public boolean configured() {
		return delegate != null;
	}

	@Override
	public ObjectStorage.PresignedUpload presignPut(String objectKey, String contentType, long sizeBytes, Duration ttl) {
		return require().presignPut(objectKey, contentType, sizeBytes, ttl);
	}

	@Override
	public Optional<ObjectStorage.StoredObject> inspect(String objectKey, int headBytes) {
		return require().inspect(objectKey, headBytes);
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
			throw new DomainRuleViolation("storage_not_configured", "Uploads need a private storage bucket");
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
