-- A product may be published without its own reference. Variant references stay required.
do $$
declare
  cname text;
begin
  select con.conname into cname
  from pg_constraint con
  join pg_class rel on rel.oid = con.conrelid
  where rel.relname = 'products'
    and con.contype = 'c'
    and pg_get_constraintdef(con.oid) ilike '%sku is not null%';
  if cname is not null then
    execute format('alter table products drop constraint %I', cname);
  end if;
end $$;
