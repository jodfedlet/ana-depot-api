-- Manual online payment (MonCash / NatCash). The customer pays OUTSIDE Ana Dépôt (in the MonCash or NatCash app) to the store's number and uploads a receipt; staff verify it and,
-- only then, the money is posted to the EXISTING payment ledger (payments + ledger_entries stay the only record of money). Nothing here talks to MonCash or NatCash.
--
--   payment_method_settings   the recipient number per method (admin configuration). A method is offered only while enabled AND it has a valid +509 number.
--   manual_payments           one payment request per reservation: method, expected amount/currency, the recipient number AS SHOWN to the customer (snapshot), verification state.
--   manual_payment_receipts   every receipt ever submitted (insert-only; the file lives in the PRIVATE receipts bucket, never in the public images bucket).
--   manual_payment_events     append-only verification history (who, when, why).
--   staff_alerts              in-app notifications for the team (written in the same transaction as the business fact; deduplicated).

alter table payments drop constraint payments_payment_method_check;
alter table payments add constraint payments_payment_method_check check (payment_method in ('CASH_AT_PICKUP', 'STRIPE_CHECKOUT', 'MONCASH', 'NATCASH'));

create table payment_method_settings (
    method          varchar(20) primary key check (method in ('MONCASH', 'NATCASH')),
    recipient_phone varchar(16) check (recipient_phone is null or recipient_phone ~ '^\+509[2-9][0-9]{7}$'),
    enabled         boolean     not null default false,
    version         bigint      not null default 0,
    updated_by      uuid,
    updated_at      timestamptz not null,
    check (not enabled or recipient_phone is not null)
);
alter table payment_method_settings enable row level security;

create table manual_payments (
    id                   uuid          primary key,
    reservation_id       uuid          not null references reservations (id),
    method               varchar(20)   not null check (method in ('MONCASH', 'NATCASH')),
    currency             varchar(3)    not null,
    expected_amount      numeric(19,2) not null check (expected_amount > 0),
    recipient_phone      varchar(16)   not null check (recipient_phone ~ '^\+509[2-9][0-9]{7}$'),
    status               varchar(24)   not null check (status in ('AWAITING_PAYMENT', 'RECEIPT_SUBMITTED', 'UNDER_REVIEW', 'CONFIRMED', 'REJECTED', 'RESUBMISSION_REQUIRED', 'CANCELLED')),
    resubmission_allowed boolean       not null default true,
    receipt_count        int           not null default 0 check (receipt_count >= 0),
    current_receipt_id   uuid,
    reason               varchar(1000),
    review_started_by    uuid,
    review_started_at    timestamptz,
    decided_by           uuid,
    decided_at           timestamptz,
    verified_amount      numeric(19,2) check (verified_amount is null or verified_amount > 0),
    verified_currency    varchar(3),
    ledger_payment_id    uuid references payments (id),
    requires_attention   boolean       not null default false,
    attention_reason     varchar(60),
    version              bigint        not null default 0,
    created_at           timestamptz   not null,
    updated_at           timestamptz   not null,
    foreign key (reservation_id, currency) references reservation_totals (reservation_id, currency),
    -- a confirmed payment always names who confirmed it, when, the verified amount and the ledger payment it became
    check (status <> 'CONFIRMED' or (ledger_payment_id is not null and verified_amount is not null and verified_currency = currency and decided_by is not null and decided_at is not null)),
    check (status not in ('REJECTED', 'RESUBMISSION_REQUIRED') or (reason is not null and decided_by is not null and decided_at is not null)),
    check (status in ('AWAITING_PAYMENT', 'CANCELLED') or receipt_count > 0)
);
-- one live payment request per reservation: a double click, a retry or a second instance can never create another one
create unique index manual_payments_one_live on manual_payments (reservation_id) where status <> 'CANCELLED';
create unique index manual_payments_ledger_uq on manual_payments (ledger_payment_id) where ledger_payment_id is not null;
create index manual_payments_queue_idx on manual_payments (status, updated_at);
create index manual_payments_attention_idx on manual_payments (updated_at) where requires_attention;
alter table manual_payments enable row level security;

create table manual_payment_receipts (
    id                   uuid         primary key,
    manual_payment_id    uuid         not null references manual_payments (id),
    sequence             int          not null check (sequence >= 1),
    storage_key          varchar(300) not null unique,
    content_type         varchar(60)  not null,
    size_bytes           bigint       not null check (size_bytes > 0),
    sha256               varchar(64)  not null,
    submitted_at         timestamptz  not null,
    submitted_by_kind    varchar(10)  not null,
    submitted_by_user_id uuid,
    unique (manual_payment_id, sequence),
    -- the same file cannot be submitted twice for the same payment
    unique (manual_payment_id, sha256)
);
create index manual_payment_receipts_sha_idx on manual_payment_receipts (sha256);
create trigger manual_payment_receipts_immutable before update or delete on manual_payment_receipts for each row execute function prevent_mutation();
alter table manual_payment_receipts enable row level security;

alter table manual_payments add constraint manual_payments_current_receipt_fk foreign key (current_receipt_id) references manual_payment_receipts (id);

create table manual_payment_events (
    id                uuid          primary key,
    manual_payment_id uuid          not null references manual_payments (id),
    type              varchar(30)   not null,
    from_status       varchar(24),
    to_status         varchar(24)   not null,
    actor_kind        varchar(10)   not null,
    actor_user_id     uuid,
    reason            varchar(1000),
    receipt_id        uuid references manual_payment_receipts (id),
    amount            numeric(19,2),
    currency          varchar(3),
    created_at        timestamptz   not null
);
create index manual_payment_events_payment_idx on manual_payment_events (manual_payment_id, created_at);
create trigger manual_payment_events_immutable before update or delete on manual_payment_events for each row execute function prevent_mutation();
alter table manual_payment_events enable row level security;

create table staff_alerts (
    id                uuid         primary key,
    dedupe_key        varchar(200) not null unique,
    type              varchar(40)  not null,
    audience          varchar(20)  not null check (audience in ('RESERVATIONS', 'PAYMENTS_VERIFY')),
    reservation_id    uuid references reservations (id),
    manual_payment_id uuid references manual_payments (id),
    reference         varchar(30),
    created_at        timestamptz  not null,
    acknowledged_at   timestamptz,
    acknowledged_by   uuid,
    check ((acknowledged_at is null) = (acknowledged_by is null) or acknowledged_at is not null)
);
create index staff_alerts_open_idx on staff_alerts (created_at desc) where acknowledged_at is null;
create index staff_alerts_created_idx on staff_alerts (created_at desc);
alter table staff_alerts enable row level security;
