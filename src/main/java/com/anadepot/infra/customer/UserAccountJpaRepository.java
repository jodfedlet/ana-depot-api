package com.anadepot.infra.customer;

import com.anadepot.core.customer.model.AccountStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface UserAccountJpaRepository extends JpaRepository<UserAccountEntity, UUID> {

	@Query("select u.status from UserAccountEntity u where u.authUserId = :id")
	Optional<AccountStatus> findStatus(@Param("id") UUID authUserId);

	@org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
	@Query("select u from UserAccountEntity u where u.authUserId = :id")
	Optional<UserAccountEntity> lockById(@Param("id") UUID authUserId);

	record StatusRow(UUID authUserId, AccountStatus status) {
	}

	@Query("select new com.anadepot.infra.customer.UserAccountJpaRepository$StatusRow(u.authUserId, u.status) from UserAccountEntity u where u.authUserId in :ids")
	List<StatusRow> findStatuses(@Param("ids") Collection<UUID> ids);
}
