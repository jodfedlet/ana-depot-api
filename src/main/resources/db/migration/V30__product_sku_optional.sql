-- Owner decision 2026-12-09: the reference (SKU) is optional everywhere, for a product and for its variants; publishing never requires it.
-- Replaces the rule restored by V29. Existing references are kept. A blank value means "no reference" and is stored as NULL, because the
-- UNIQUE constraints on products.sku and product_variants.sku apply to blank text but not to NULL.
alter table products drop constraint if exists products_sku_required_unless_draft;
update products set sku = null where sku is not null and btrim(sku) = '';
alter table products add constraint products_sku_not_blank check (sku is null or btrim(sku) <> '');

alter table product_variants alter column sku drop not null;
update product_variants set sku = null where sku is not null and btrim(sku) = '';
alter table product_variants add constraint product_variants_sku_not_blank check (sku is null or btrim(sku) <> '');
