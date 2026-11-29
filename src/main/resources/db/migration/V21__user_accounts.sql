-- Application account of a signed-in person, keyed by the identity provider's user id (the verified token's `sub`).
--
-- Supabase Auth only says WHO someone is. What Ana Dépôt knows and decides about that person lives here and in our other tables:
--   - preferences the person chose (currency, language), returned by GET /api/v1/me and changed with PUT /api/v1/me/preferences;
--   - the account status the STORE decides (ACTIVE, or SUSPENDED by staff), enforced by the API on every request.
-- The customer profile (name, phone) stays in `customers`: that table requires a name and phone number, which a person who has just
-- signed up does not have yet, so it cannot hold preferences or a status. A missing row means ACTIVE with no preferences: the row is
-- created on the first change. No foreign key to the identity provider: the database stays independent of it (ADR 0016).
create table user_accounts (
    auth_user_id       uuid        primary key,
    status             varchar(12) not null default 'ACTIVE' check (status in ('ACTIVE', 'SUSPENDED')),
    preferred_currency varchar(3)  references currencies (code),
    preferred_locale   varchar(8)  check (preferred_locale in ('fr', 'ht')),
    status_changed_at  timestamptz,
    status_changed_by  uuid,
    created_at         timestamptz not null,
    updated_at         timestamptz not null,
    version            bigint      not null default 0,
    check ((status = 'ACTIVE') or (status_changed_at is not null))
);
alter table user_accounts enable row level security;
