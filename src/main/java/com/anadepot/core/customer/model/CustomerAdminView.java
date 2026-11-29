package com.anadepot.core.customer.model;

import java.time.Instant;

/**
 * A customer as staff see it: the record, its version for optimistic concurrency, and its reservation activity. {@code summary} is null in lists. {@code accountStatus} is the
 * status of the linked sign-in account (null for a guest record: a guest has no account to suspend).
 */
public record CustomerAdminView(Customer customer, long version, Instant updatedAt, CustomerActivity activity, CustomerSummary summary, AccountStatus accountStatus) {
}
