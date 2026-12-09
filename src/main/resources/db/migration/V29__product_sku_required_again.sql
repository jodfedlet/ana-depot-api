-- Owner decision 2026-12-08: the product reference (SKU) stays mandatory. Only a DRAFT may lack one, as V1 required
-- ("check (status = 'DRAFT' or sku is not null)") until V27 (WIP commit 7ddd6d3, 2026-11-29) dropped that check.
--
-- Safe restore. This migration NEVER invents a SKU and NEVER changes an existing one:
--   * if a published (ACTIVE or INACTIVE) product has no SKU, or a blank one, the migration stops with the ids to fix and changes nothing
--     (the transaction is rolled back; the application does not start on this version). Fix those products (give each its real reference,
--     or move it back to DRAFT), then deploy again;
--   * duplicates are already impossible: products.sku keeps its UNIQUE constraint (V1, untouched by V27). Case or spacing variants
--     ("AB-1" / "ab-1 ") are reported by the pre-deploy check in docs/migration (they are distinct values, so nothing is blocked here).
do $$
declare
  offenders text;
  offender_count int;
begin
  select count(*), string_agg(id::text || ' (' || status || ')', ', ' order by id)
    into offender_count, offenders
  from (select id, status from products where status <> 'DRAFT' and (sku is null or btrim(sku) = '') order by id limit 50) o;
  if offender_count > 0 then
    raise exception 'V29: % published product(s) have no SKU (first 50: %). Give each its real SKU or move it back to DRAFT, then deploy again. No data was changed.',
      (select count(*) from products where status <> 'DRAFT' and (sku is null or btrim(sku) = '')), offenders;
  end if;
end $$;

alter table products
  add constraint products_sku_required_unless_draft check (status = 'DRAFT' or (sku is not null and btrim(sku) <> ''));
