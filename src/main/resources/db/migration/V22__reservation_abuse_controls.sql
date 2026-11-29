-- Pending guest reservations are no longer one customer row per phone number: a phone is not proof of identity.
-- References issued from now on may be longer (still ANA- plus the unambiguous alphabet). Existing 6-character references stay valid.

alter table reservations drop constraint if exists reservations_reference_check;

do $$
declare c name;
begin
  for c in
    select con.conname
    from pg_constraint con
    where con.conrelid = 'reservations'::regclass
      and con.contype = 'c'
      and pg_get_constraintdef(con.oid) like '%ANA-%'
  loop
    execute format('alter table reservations drop constraint %I', c);
  end loop;
end $$;

alter table reservations add constraint reservations_reference_format check (reference ~ '^ANA-[A-Z2-9]{6,12}$');

drop index if exists customers_guest_phone_uq;

create index if not exists reservations_pending_created_idx on reservations (created_at) where status = 'PENDING_REVIEW';

create index if not exists reservations_pending_phone_idx on reservations (contact_dial_code, contact_phone) where status = 'PENDING_REVIEW';
