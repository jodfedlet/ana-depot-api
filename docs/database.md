# PostgreSQL schema

PostgreSQL + Flyway (`src/main/resources/db/migration`) + Hibernate `ddl-auto=validate` (entities must match the schema; production never auto-generates DDL).
Test databases are disposable Testcontainers instances running the same migrations.

## Provider independence (architectural guarantee)
The database is **standard PostgreSQL 14+ with no extension**, whoever hosts it: Supabase, Azure Database for PostgreSQL, AWS RDS for PostgreSQL or plain PostgreSQL in Docker. The same jar runs on all of them; moving
between them is a change of `SPRING_DATASOURCE_URL/USERNAME/PASSWORD` (plus optional Flyway/pool/TLS settings) and nothing else: no business code, API or migration changes. Business code never names a provider
(`ProviderIndependenceConventionTest`). Flyway owns the schema, JPA owns all business persistence, one owning role runs both. Authentication (Supabase Auth) and object storage (Cloudflare R2) are independent of the database host.
Contract, configuration, TLS, the role, per-provider notes and what is verified: [database-providers.md](database-providers.md); decision and migration rules: [ADR 0016](adr/0016-database-provider-independence.md);
Supabase-only operations: [supabase-database.md](supabase-database.md).

## Migrations (ordered)
| Version | File | Content |
|---|---|---|
| V1 | `V1__catalog.sql` | `currencies` (seeded HTG, USD — reference data), `categories`, `category_attribute_definitions`, `category_attribute_options`, `products`, `product_attribute_values`, `product_images`, `product_variants`, `product_variant_axis_values`, `product_prices`, `wholesale_price_tiers`, `variant_prices` |
| V2 | `V2__customers_and_inventory.sql` | `customers`, `inventory_items`, `inventory_movements`, `prevent_mutation()` trigger function |
| V3 | `V3__reservations.sql` | `reservations`, `reservation_totals`, `reservation_lines`, `reservation_status_history`, `reservation_notes` |
| V4 | `V4__payments_and_ledger.sql` | `payments`, `ledger_entries` |
| V5 | `V5__platform.sql` | `outbox_events`, `idempotency_keys`, `processed_events`, `audit_events`, `rate_limit_counters`, `upload_intents`, `staff_members` |

| V6 | `V6__store_settings.sql` | `store_settings` (key/value jsonb with optimistic `version`, `updated_by`, `updated_at`): today only the pickup configuration; no default row, so pickup is "not configured" until the owner saves it |
| V7 | `V7__catalog_search.sql` | `products.sort_name`, supporting indexes (status/created, brand, active price per currency, attribute values, inventory by product). Its `search_text` column was superseded by V8 |
| V8 | `V8__catalog_fulltext_search.sql` | `products.search_vector tsvector` + GIN index `products_search_vector_idx` (`fastupdate = off`), safe SQL backfill, drops `search_text` (docs/search.md, ADR 0015) |
| V9 | `V9__customer_accounts.sql` | drops `unique (dial_code, phone)` on `customers`; `customers_guest_phone_uq` = unique `(dial_code, phone)` **where `auth_user_id is null`** (guests only); `auth_user_id` stays unique (V2); `reservations_customer_created_idx (customer_id, created_at desc, id)` replaces `reservations_customer_idx`. Registered customers are separate records and are never merged with guests. **V22 drops `customers_guest_phone_uq`**: a new guest reservation always inserts a new unverified customer, even when the phone already exists |
| V10 | `V10__product_image_object_key.sql` | `product_images.object_key` (nullable; unique when present): the stored object behind an image, so deleting the image deletes exactly that object |
| V11 | `V11__data_api_lockdown.sql` | Row Level Security enabled with **no policies** on every application table; when the Supabase roles `anon`/`authenticated`/`service_role` exist: all privileges on tables, sequences and functions of `public` revoked from them (and from PUBLIC for functions), default privileges revoked. Idempotent, harmless on plain PostgreSQL. Numbered LAST on purpose (it must see every table); new tables added by later migrations must enable RLS themselves (ADR 0013, docs/supabase-database.md) |
| V12 | `V12__reservation_terms.sql` | `reservations.terms_version` (nullable text) and `terms_accepted_at`; check: a version implies an acceptance time. The acceptance time is always stored; the version only when `ana.legal.terms-version` is configured (the legal text is not in this repository) |
| V13 | `V13__customer_version.sql` | `customers.version bigint not null default 0`: optimistic concurrency for staff corrections of a guest's contact details |
| V32 | `V32__orders_delivery.sql` | `delivery_zones`, `delivery_zone_areas`, `delivery_zone_rates` (RLS enabled; nothing seeded); `reservations` gains fulfillment method, chosen payment method, the delivery snapshot (zone, fee, address, estimate) and `dispatched_at`, with checks that a delivery order is complete; `payments` accepts `CASH_ON_DELIVERY`. Existing rows become pickup orders and keep their values |
| V33 | `V33__structured_delivery_address.sql` | Structured delivery address on `reservations`: ISO `delivery_country`; for Haiti the dataset identifiers and names of department, commune and optional communal section (`delivery_department_id/_name`, `delivery_commune_id`, `delivery_section_id/_name`); elsewhere `delivery_region`, `delivery_city`, `delivery_district`, `delivery_postal_code`; plus `delivery_address_line2`, `delivery_landmark`, `delivery_phone`. Existing delivery orders are backfilled as Haitian with their department's identifier and name (commune identifier left null). Checks: a Haitian address names department and commune, another country names its city and no Haitian division. `delivery_zone_areas.commune_id` (dataset identifier). The dataset itself is not a table (`docs/geo-data.md`) |

Note: V1, V3, V4 and V5 were corrected once before any deployment (a `varvarchar` typo made them invalid SQL, so they could not have been applied anywhere);
from the first successful application onward they are immutable.

**Conventions.** `V<n>__<description>.sql`, strictly increasing. Released migrations are immutable (never edit, rename, renumber, merge; never `flyway repair`, never disable validation);
schema changes = the next version, data-preserving. No migration invents values for existing rows (the only seed is the `currencies` reference table). Money: `numeric(19,2)`
(both launch currencies have 2 decimals; a currency with a different number of decimals needs a new migration). Currency columns: `varchar(3)` with a foreign key to `currencies`
(adding a currency = a data migration inserting a row + a `SupportedCurrency` constant). Ids are application-generated UUIDs. Localized text and snapshots are `jsonb`. Timestamps `timestamptz`.
Optimistic `version` on mutable aggregates (products, categories, reservations, inventory items).

## Relationships
```mermaid
erDiagram
  categories ||--o{ category_attribute_definitions : ""
  category_attribute_definitions ||--o{ category_attribute_options : ""
  categories ||--o{ products : ""
  products ||--o{ product_prices : "unique(product_id,currency)"
  product_prices ||--o{ wholesale_price_tiers : "FK(product_id,currency)"
  products ||--o{ product_variants : ""
  product_variants ||--o{ variant_prices : "FK(variant_id,product_id) + FK(product_id,currency)"
  products ||--o{ inventory_items : "one per product OR per variant"
  inventory_items ||--o{ inventory_movements : "append-only"
  customers ||--o{ reservations : ""
  reservations ||--|{ reservation_totals : "one per currency"
  reservations ||--|{ reservation_lines : "FK(reservation_id,currency) -> totals"
  reservations ||--o{ reservation_status_history : ""
  reservations ||--o{ reservation_notes : ""
  reservation_totals ||--o{ payments : "FK(reservation_id,currency)"
  payments ||--o{ ledger_entries : ""
  reservation_totals ||--o{ ledger_entries : "FK(reservation_id,currency)"
  ledger_entries ||--o| ledger_entries : "reverses (unique, same currency)"
```
The product-and-price part, in words: one `products` row; 1..N `product_prices` rows (one per currency); tiers attach to a price via the **composite** key `(product_id, currency)`;
one `inventory_items` row per product/variant (a second one is impossible: partial unique indexes) shared by all currencies.

## Constraints enforced by PostgreSQL (all attacked directly in `*ConstraintsIntegrationTest`)
* **Currency**: FK to `currencies` (unsupported currency rejected). One price row per (product, currency). Tier ⇒ price of the same currency exists. Variant price ⇒ the variant belongs to that product and the product is priced in that currency.
* **Prices**: `retail > 0`; `sale` null or `0 < sale < retail`; `min_order_quantity ≥ 1`; tier `min_quantity ≥ 2`, `unit_price > 0`; unique tier quantity per product+currency.
* **Uniqueness**: SKU unique across products and across variants; slug, category slug, reservation reference (`^ANA-[A-Z2-9]{6,12}$`; new references are 10 characters), upload object key; idempotency key per (actor scope, operation, key); processed event per (consumer, event id). Guest phones are not unique (V22).
* **Attributes**: only CHOICE attributes filterable/variant axis; an attribute value holds exactly one of option/text/number; an option must belong to the stated attribute (composite FK); one value per (product, attribute).
* **Product lifecycle**: a non-DRAFT product must have a SKU.
* **Inventory**: `on_hand ≥ 0`, `reserved ≥ 0`; untracked ⇒ both 0; one position per product (variant null) and per variant; a variant position's product must own the variant; `SALE` movement ⇔ has a reservation; `balance_after ≥ 0`; movements immutable (trigger).
* **Reservations**: totals one row per currency, `total > 0`, `paid ≥ 0`; line currency must have a total row (deferred composite FK); `line_total = unit_price × quantity`; `WHOLESALE ⇔ tier recorded`; `quantity > 0`; READY/COLLECTED need `ready_at`; history `(reservation, seq)` unique.
* **Payments/ledger**: payment `amount > 0`, method in (`CASH_AT_PICKUP`), currency must be one the reservation owes (composite FK); ledger `amount ≠ 0`; received ⇒ positive + payment; reversal ⇒ negative + references the entry it reverses (same currency, unique ⇒ reversed once) + payment; adjustment ⇒ reason; one receipt entry per payment; **payments, ledger, audit events and inventory movements cannot be UPDATEd or DELETEd** (`prevent_mutation` trigger).
* Deferrable (initially deferred) constraints exist where a parent and its children are inserted together (tiers/variant prices ↔ prices, reservation lines ↔ totals, replaced rows with the same natural key).

## Rules enforced in the application only (cannot be a simple constraint)
* Wholesale tier ordering/price relationships (ascending quantities, falling prices, below base price) and "tiers only when wholesale is enabled" — `ProductPrice` constructor.
* An attribute value's type matches its definition; the attribute belongs to the product's category; variant axes are category variant-axis attributes — `CatalogServiceImpl.saveProduct`.
* `reservation_totals.total_amount` = per-currency sum of the lines (domain constructor; tested). `reservation_totals.paid_amount` = ledger sum (cache; `PaymentService.reconcile`).
* A reversal's amount is the negation of the entry it reverses. A product with variants has stock per variant, not per product. Product SKU vs variant SKU cross-uniqueness.
* `inventory_items.reserved` equals the quantity held by open reservations (maintained by the use cases under lock; reconcilable, tested).

## Catalog search
`products.search_vector` (weights A names, B SKU/variant SKUs/brand/category name, C description, D attribute labels/values) is written by the catalog use cases in the transaction of every
product/category change (never by a trigger or generated column: it depends on other tables) and rebuilt by `POST /api/v1/admin/catalog/search/reindex`. See docs/search.md.

## Platform tables
`outbox_events` (ADR 0002), `idempotency_keys` (ADR 0004), `processed_events` (ADR 0006), `audit_events` (append-only audit trail), `rate_limit_counters` (ADR 0008),
`upload_intents` (ADR 0007), `staff_members` (authorization boundary, docs/auth.md).
