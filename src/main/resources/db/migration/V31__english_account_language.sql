-- English joins French and Haitian Creole as an interface language, so an account may prefer it. Reservations and notifications have no database constraint on locale.
alter table user_accounts drop constraint user_accounts_preferred_locale_check;
alter table user_accounts add constraint user_accounts_preferred_locale_check check (preferred_locale in ('fr', 'ht', 'en'));
