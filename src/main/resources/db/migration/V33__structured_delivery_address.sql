-- Delivery addresses become structured: an ISO 3166-1 country, and for Haiti the department, commune and optional communal section of the administrative dataset
-- (src/main/resources/geo/haiti, identifiers such as HT01 / HT0111 / HT0111-01) with their names as snapshots; other countries keep region, city, district and postal code.
-- Nothing is deleted: existing delivery orders are Haitian, keep their department and typed commune, and get the department's dataset identifier and name.
-- Their commune identifier stays null (a typed name cannot be matched without accent folding, which PostgreSQL only has as an extension).

alter table reservations
    add column delivery_country         varchar(2),
    add column delivery_department_id   varchar(8),
    add column delivery_department_name varchar(80),
    add column delivery_commune_id      varchar(16),
    add column delivery_section_id      varchar(24),
    add column delivery_section_name    varchar(120),
    add column delivery_region          varchar(80),
    add column delivery_city            varchar(80),
    add column delivery_district        varchar(80),
    add column delivery_postal_code     varchar(16),
    add column delivery_address_line2   varchar(120),
    add column delivery_landmark        varchar(200),
    add column delivery_phone           varchar(32);

update reservations
   set delivery_country = 'HT',
       delivery_department_id = case delivery_department
           when 'OUEST' then 'HT01' when 'SUD_EST' then 'HT02' when 'NORD' then 'HT03' when 'NORD_EST' then 'HT04' when 'ARTIBONITE' then 'HT05'
           when 'CENTRE' then 'HT06' when 'SUD' then 'HT07' when 'GRAND_ANSE' then 'HT08' when 'NORD_OUEST' then 'HT09' when 'NIPPES' then 'HT10' end,
       delivery_department_name = case delivery_department
           when 'OUEST' then 'Ouest' when 'SUD_EST' then 'Sud-Est' when 'NORD' then 'Nord' when 'NORD_EST' then 'Nord-Est' when 'ARTIBONITE' then 'Artibonite'
           when 'CENTRE' then 'Centre' when 'SUD' then 'Sud' when 'GRAND_ANSE' then 'Grande''Anse' when 'NORD_OUEST' then 'Nord-Ouest' when 'NIPPES' then 'Nippes' end
 where fulfillment_method = 'DELIVERY';

-- A delivery order still names its zone, fee, country and street; WHERE in the country depends on the country.
alter table reservations drop constraint reservations_delivery_complete;
alter table reservations add constraint reservations_delivery_complete check (
    (fulfillment_method = 'DELIVERY') =
    (delivery_zone_id is not null and delivery_zone_name is not null and delivery_fee is not null and delivery_country is not null and delivery_street is not null));
alter table reservations add constraint reservations_delivery_haiti_place check (
    delivery_country is distinct from 'HT'
    or (delivery_department is not null and delivery_department_id is not null and delivery_department_name is not null and delivery_commune is not null));
alter table reservations add constraint reservations_delivery_foreign_place check (
    delivery_country is null or delivery_country = 'HT'
    or (delivery_city is not null and delivery_department is null and delivery_commune_id is null and delivery_section_id is null));
alter table reservations add constraint reservations_delivery_section_named check ((delivery_section_id is null) = (delivery_section_name is null));

-- A zone's commune is chosen from the dataset: its identifier is kept beside the name (null for areas typed before).
alter table delivery_zone_areas add column commune_id varchar(16);
alter table delivery_zone_areas add constraint delivery_zone_areas_commune_named check (commune_id is null or commune is not null);
