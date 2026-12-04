-- Every browser upload now goes to a PRIVATE bucket first and what is kept is written by the server under a new key (docs/storage-r2.md).
-- upload_intents.object_key is the temporary key; published_key is the public image written after verification.
alter table upload_intents add column published_key varchar(300) unique;
alter table upload_intents add column temporary_deleted_at timestamptz;
-- Rows from before this change: object_key was itself the published key. A verified one must never be treated as temporary; an unfinished one keeps
-- temporary_deleted_at empty so that the cleanup removes whatever was uploaded for it.
update upload_intents set published_key = object_key where status = 'VERIFIED';
update upload_intents set temporary_deleted_at = coalesce(completed_at, created_at) where status <> 'REQUESTED';
create index upload_intents_temporary_idx on upload_intents (expires_at) where temporary_deleted_at is null;

-- "Whoever proved they own this reservation may upload ONE receipt of this type and size until this time". The client never chooses a key.
create table receipt_upload_intents (
    id                    uuid         primary key,
    manual_payment_id     uuid         not null references manual_payments (id),
    reservation_id        uuid         not null references reservations (id),
    staging_key           varchar(300) not null unique,
    declared_content_type varchar(60)  not null,
    declared_size         bigint       not null check (declared_size > 0),
    status                varchar(12)  not null check (status in ('REQUESTED', 'VERIFIED', 'REJECTED', 'EXPIRED')),
    expires_at            timestamptz  not null,
    receipt_id            uuid         references manual_payment_receipts (id),
    created_at            timestamptz  not null,
    completed_at          timestamptz,
    temporary_deleted_at  timestamptz,
    check ((status = 'VERIFIED') = (receipt_id is not null))
);
create index receipt_upload_intents_temporary_idx on receipt_upload_intents (expires_at) where temporary_deleted_at is null;
alter table receipt_upload_intents enable row level security;
