# Geographic reference data

## Countries
ISO 3166-1 alpha-2, the 249 assigned codes (territories included), in `core/delivery/model/IsoCountries.java`. `IsoCountriesTest` checks the list against the JDK's ISO
table; the storefront ships the same list (`ana-depot-web/src/lib/geo/countries.ts`) and names countries with the browser's `Intl.DisplayNames`. Countries are identified by code only.

## Haiti: departments, communes, communal sections
* **Source**: Open Admin Data, <https://github.com/open-admin-data/haiti-administrative-divisions>, file `data/hierarchy.json`, licence **CC-BY-4.0**.
  Attribution: "Data from Open Admin Data (https://openadmindata.org/ht/) — CC-BY-4.0". The public endpoint repeats it in `source`.
* **Version**: commit `5fd050b3c5460b6a6e73ea25660d05de78db0e72`, retrieved 2026-12-11, SHA-256 `0b331f52d556a25689ef2b7d8c11e9d4491b2510f9db04509cf1dd4100d6dd9b`
  (all recorded in `src/main/resources/geo/haiti/source.properties`).
* **Contents (verified)**: 10 departments, 140 communes, 570 communal sections, 720 unique identifiers; every commune has at least one section.
  Identifiers: `HT01` (department), `HT0111` (commune), `HT0111-01` (section). Names are the dataset's `name.local` spelling ("Gonaïves", "Grande'Anse").
* **Storage**: the file is committed verbatim in `src/main/resources/geo/haiti/hierarchy.json` and loaded once at start-up (`infra/delivery/HaitiDivisionsConfig`). It is not
  copied into database tables: it is read-only reference data, and orders keep their own snapshot (identifiers + names) so a later update never rewrites an order.
  The API never downloads it at run time.
* **Integrity**: start-up fails if the file is missing, its SHA-256 differs from `source.properties`, the counts differ, an identifier repeats, a commune names an unknown
  department or a section an unknown commune. Nothing is completed or invented.
* **Update**: `dev/geo/update-haiti-divisions.sh <commit-sha>` downloads that commit's file, rewrites `source.properties` (revision, date, SHA-256, counts); then run
  `HaitiDivisionsDatasetTest`, `AddressInputTest` and check that no identifier used by orders or zones disappeared (orders keep their names either way).
* **Departments and older data**: `HaitiDepartment` (the codes orders and zones used before the dataset) maps each code to its dataset identifier. Orders placed before V33 got
  `delivery_country = 'HT'` and their department's identifier and name; their commune stays the typed name (no identifier).
