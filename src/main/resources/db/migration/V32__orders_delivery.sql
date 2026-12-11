-- Online store: an order is now received by PICKUP or by home DELIVERY, and records how the customer chose to pay.
-- Delivery zones are the store's own configuration (nothing is inserted). Existing orders are pickup orders and keep every value they had.

create table delivery_zones (
    id            uuid        primary key,
    name          varchar(80) not null,
    status        varchar(10) not null check (status in ('ACTIVE', 'PAUSED', 'INACTIVE')),
    min_days      integer     check (min_days between 0 and 60),
    max_days      integer     check (max_days between 0 and 60),
    delivery_days varchar(80),                                 -- comma-separated days of the week, null = not stated
    notes         jsonb       check (notes is null or jsonb_typeof(notes) = 'object'),
    version       bigint      not null default 0,
    created_at    timestamptz not null,
    updated_at    timestamptz not null,
    updated_by    uuid,
    check (min_days is null or max_days is null or min_days <= max_days)
);
create unique index delivery_zones_name_uq on delivery_zones (lower(name));
alter table delivery_zones enable row level security;

create table delivery_zone_areas (
    id         uuid         primary key,
    zone_id    uuid         not null references delivery_zones (id) on delete cascade,
    position   integer      not null check (position >= 0),
    department varchar(20)  not null,
    commune    varchar(80),
    locality   varchar(80),
    check (locality is null or commune is not null)
);
create index delivery_zone_areas_zone_idx on delivery_zone_areas (zone_id);
alter table delivery_zone_areas enable row level security;

create table delivery_zone_rates (
    id            uuid          primary key,
    zone_id       uuid          not null references delivery_zones (id) on delete cascade,
    currency      varchar(3)    not null references currencies (code),
    fee           numeric(19,2) not null check (fee >= 0),
    minimum_order numeric(19,2) check (minimum_order > 0),
    unique (zone_id, currency)
);
alter table delivery_zone_rates enable row level security;

alter table reservations
    add column fulfillment_method  varchar(10)   not null default 'PICKUP' check (fulfillment_method in ('PICKUP', 'DELIVERY')),
    add column payment_method      varchar(20)   check (payment_method in ('CASH_AT_PICKUP', 'CASH_ON_DELIVERY', 'STRIPE_CHECKOUT', 'MONCASH', 'NATCASH')),
    add column delivery_zone_id    uuid          references delivery_zones (id),
    add column delivery_zone_name  varchar(80),
    add column delivery_fee        numeric(19,2) check (delivery_fee >= 0),
    add column delivery_department varchar(20),
    add column delivery_commune    varchar(80),
    add column delivery_locality   varchar(80),
    add column delivery_street     varchar(200),
    add column delivery_directions varchar(500),
    add column delivery_min_days   integer,
    add column delivery_max_days   integer,
    add column dispatched_at       timestamptz;

alter table reservations add constraint reservations_delivery_complete check (
    (fulfillment_method = 'DELIVERY') =
    (delivery_zone_id is not null and delivery_zone_name is not null and delivery_fee is not null
        and delivery_department is not null and delivery_commune is not null and delivery_street is not null));
alter table reservations add constraint reservations_dispatch_delivery_only check (dispatched_at is null or fulfillment_method = 'DELIVERY');

create index reservations_delivery_zone_idx on reservations (delivery_zone_id) where delivery_zone_id is not null;
create index reservations_fulfillment_idx on reservations (fulfillment_method, status);

alter table payments drop constraint payments_payment_method_check;
alter table payments add constraint payments_payment_method_check
    check (payment_method in ('CASH_AT_PICKUP', 'CASH_ON_DELIVERY', 'STRIPE_CHECKOUT', 'MONCASH', 'NATCASH'));
