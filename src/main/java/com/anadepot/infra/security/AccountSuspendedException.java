package com.anadepot.infra.security;

/** A suspended account's token was used where the work would be linked to that account. Answered 403 {@code account_suspended} (GlobalExceptionHandler). */
public class AccountSuspendedException extends RuntimeException {

	public AccountSuspendedException() {
		super("This account is suspended. Contact the store.");
	}
}
