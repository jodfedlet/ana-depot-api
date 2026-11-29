-- Run ONCE in the Supabase dashboard: SQL Editor, on the project whose users sign in to the store (docs/auth.md, "Administrators managed in Supabase").
-- Before running: replace __API_URL__ below with the API's public https address (no trailing slash), and create the vault secret (step 5 of the guide).
-- Tested against the local Supabase stack (GoTrue + pg_net + Vault); NOT yet run on a hosted project.
--
-- Ana Dépôt: tell the store's API when a user's administrator role, ban state or existence changes.
-- Sends ONLY what the API needs (id, trusted role list, ban and deletion state, change time): never the password hash, tokens or e-mail.
create schema if not exists ana_sync;          -- not in the "public" schema: that one is exposed through the Data API
revoke all on schema ana_sync from public, anon, authenticated;

create or replace function ana_sync.notify_user_change() returns trigger
language plpgsql security definer set search_path = '' as $fn$
declare
  r auth.users;
  secret text;
begin
  r := case when tg_op = 'DELETE' then old else new end;
  select decrypted_secret into secret from vault.decrypted_secrets where name = 'ana_webhook_secret';
  if secret is null then
    raise warning 'ana_sync: the vault secret ana_webhook_secret is missing; the API was not told';
    return null;
  end if;
  perform net.http_post(
    url     := '__API_URL__/api/v1/webhooks/supabase/auth',
    headers := jsonb_build_object('Content-Type', 'application/json', 'X-Webhook-Secret', secret),
    body    := jsonb_build_object(
      'type', tg_op, 'schema', 'auth', 'table', 'users', 'event_at', clock_timestamp(),
      case when tg_op = 'DELETE' then 'old_record' else 'record' end,
      jsonb_build_object('id', r.id, 'raw_app_meta_data', coalesce(r.raw_app_meta_data, '{}'::jsonb),
                         'banned_until', r.banned_until, 'deleted_at', r.deleted_at, 'updated_at', r.updated_at)),
    timeout_milliseconds := 5000);
  return null;   -- an AFTER trigger: the answer is ignored; a failed delivery never blocks sign-in or user changes
end
$fn$;
revoke all on function ana_sync.notify_user_change() from public, anon, authenticated;

drop trigger if exists ana_role_sync on auth.users;
create trigger ana_role_sync after insert or update of raw_app_meta_data, banned_until, deleted_at or delete on auth.users
  for each row execute function ana_sync.notify_user_change();
