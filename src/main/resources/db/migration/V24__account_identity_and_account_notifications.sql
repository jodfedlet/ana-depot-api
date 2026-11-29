-- Local user synchronization and account e-mails (docs/auth.md, "Automatic user synchronization"; docs/notifications.md).
--
-- 1. user_accounts keeps what the identity provider told us about the person, keyed by the immutable provider user id (never by e-mail, which can change):
--      email         the address of the verified token, refreshed whenever it changes (not unique: an address change must never create or block an account);
--      display_name  the name the provider gave, DISPLAY ONLY (never used for a decision);
--      onboarded_at  set exactly once, in the same transaction that queued the welcome message: a second sign-in never welcomes twice.
alter table user_accounts add column email varchar(320);
alter table user_accounts add column display_name varchar(200);
alter table user_accounts add column onboarded_at timestamptz;

-- 2. notifications are no longer only about reservations: account messages (welcome, invitation) reference the account instead. The address is still never stored
--    in the notification: it is read from user_accounts at send time.
alter table notifications alter column reservation_id drop not null;
alter table notifications add column account_id uuid;
alter table notifications drop constraint notifications_recipient_kind_check;
alter table notifications add constraint notifications_recipient_kind_check check (recipient_kind in ('RESERVATION_CONTACT', 'ACCOUNT'));
alter table notifications add constraint notifications_subject_check check ((recipient_kind = 'RESERVATION_CONTACT' and reservation_id is not null) or (recipient_kind = 'ACCOUNT' and account_id is not null));
create index notifications_account_idx on notifications (account_id, created_at) where account_id is not null;

-- 3. One row per delivery attempt: what happened, when, with which (non personal) error code. The notification row keeps only the latest state.
create table notification_deliveries (
    id              uuid        primary key,
    notification_id uuid        not null references notifications (id) on delete cascade,   -- the log belongs to its message
    attempt         int         not null check (attempt >= 0),
    outcome         varchar(30) not null,
    error_code      varchar(60),
    occurred_at     timestamptz not null
);
create index notification_deliveries_notification_idx on notification_deliveries (notification_id, occurred_at);
alter table notification_deliveries enable row level security;
