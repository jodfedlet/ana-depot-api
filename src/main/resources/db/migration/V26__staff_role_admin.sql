-- Delegated administrator. Existing rows stay as they are; only the allowed values grow.
-- The sign-in provider's "admin" claim remains the store OWNER in the application. ADMIN is assigned on the team page.
alter table staff_members drop constraint if exists staff_members_role_check;
alter table staff_members add constraint staff_members_role_check check (role in ('OWNER', 'ADMIN', 'MANAGER', 'STAFF'));

alter table staff_invitations drop constraint if exists staff_invitations_role_check;
alter table staff_invitations add constraint staff_invitations_role_check check (role in ('OWNER', 'ADMIN', 'MANAGER', 'STAFF'));
