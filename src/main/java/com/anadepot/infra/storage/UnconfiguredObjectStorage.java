package com.anadepot.infra.storage;

import com.anadepot.core.catalog.repository.ObjectStorage;
import com.anadepot.core.shared.DomainRuleViolation;
import java.util.Optional;

/** The store used while Cloudflare R2 is not (completely) configured: every call fails clearly. It is never a fake that pretends something was stored. */
public class UnconfiguredObjectStorage implements ObjectStorage {

	private static DomainRuleViolation unavailable() {
		return new DomainRuleViolation("storage_not_configured", "Object storage is not configured");
	}

	@Override
	public Optional<StoredObject> inspect(String objectKey, int headBytes) {
		throw unavailable();
	}

	@Override
	public Optional<byte[]> read(String objectKey) {
		throw unavailable();
	}

	@Override
	public void put(String objectKey, byte[] body, String contentType) {
		throw unavailable();
	}

	@Override
	public void delete(String objectKey) {
		throw unavailable();
	}

	@Override
	public String publicUrl(String objectKey) {
		throw unavailable();
	}
}
