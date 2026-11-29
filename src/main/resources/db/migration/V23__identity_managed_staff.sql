-- Staff access that follows the identity provider's trusted role list.
--
-- `staff_members` stays the ONLY thing the API consults to authorize staff. This migration adds two facts about HOW a row got there:
--   managed_by         LOCAL    = created in this application (first administrator, invitation code, the Team page) and changed only there.
--                      IDENTITY = created and kept up to date by the synchronization of the identity provider's trusted administrator role:
--                                 granting the role creates or reactivates the row, removing it deactivates the row.
--   identity_synced_at the moment (according to the identity provider) of the newest change the synchronization applied to this row.
--                      A token or webhook event OLDER than this can never override a newer decision, so a stale access token cannot bring back
--                      access that was revoked.
-- Rows that exist today keep LOCAL: nobody gains or loses access by this migration.
alter table staff_members add column managed_by varchar(8) not null default 'LOCAL' check (managed_by in ('LOCAL', 'IDENTITY'));
alter table staff_members add column identity_synced_at timestamptz;
