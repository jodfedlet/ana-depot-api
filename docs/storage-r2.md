# Object storage: Cloudflare R2

Product images and payment receipts live in **Cloudflare R2**. The browser uploads **directly** to a **private** bucket with a short-lived presigned `PUT` URL; the backend never holds a
browser-facing credential. It reads what really arrived, verifies it, writes what it keeps **under a new key** and deletes the temporary object. Customers load product images from a **public
domain** in front of the image bucket; receipts stay private and are read through short-lived presigned `GET` links issued after an ownership or staff check.

| Bucket | Variable | Visibility | Who writes |
|---|---|---|---|
| Product images | `R2_BUCKET_NAME` | public through `R2_PUBLIC_BASE_URL` | the API only (re-encoded images). **No presigned upload ever points here** |
| Temporary uploads | `R2_UPLOADS_BUCKET_NAME`, else the receipts bucket | private | browsers, with presigned `PUT` |
| Accepted receipts | `R2_RECEIPTS_BUCKET_NAME` | private | the API only |

With neither private bucket configured, uploads are disabled (`storage_not_configured`); there is no fallback to the public bucket, and naming the public bucket as a private one stops the application.

**Supabase Storage is deliberately not used** (decision of the project owner; Supabase is used for Auth and PostgreSQL only).

Code: `infra.storage.R2ObjectStorage` (one bucket) implements the public port `ObjectStorage` and backs `ObjectStorageStagingStorage` (port `StagingStorage`) and `ObjectStorageReceiptStorage`
(port `ReceiptStorage`). It uses the AWS SDK for Java v2 `s3` module (R2 speaks the S3 protocol) with the lightweight URLConnection HTTP client. Without a complete configuration everything fails closed.

## 1. What R2 provides (from Cloudflare's documentation; each line cites its page)

| Fact | Source |
|---|---|
| S3-compatible API at `https://<ACCOUNT_ID>.r2.cloudflarestorage.com`; clients must set the region to `auto` (an empty value or `us-east-1` is aliased to `auto` for tools that cannot set it) | [Presigned URLs](https://developers.cloudflare.com/r2/api/s3/presigned-urls/), [S3 API](https://developers.cloudflare.com/r2/api/s3/api/) |
| Presigned URLs: `GET`, `PUT`, `HEAD`, `DELETE`; expiry **1 second to 7 days** (604 800 s); reusable until they expire; must be defined with an expiry | [Presigned URLs](https://developers.cloudflare.com/r2/api/s3/presigned-urls/) |
| Presigned URLs work **only on the `r2.cloudflarestorage.com` S3 domain, not on custom domains** | [Presigned URLs](https://developers.cloudflare.com/r2/api/s3/presigned-urls/) |
| If `Content-Type` is part of the signature, a request with a different `Content-Type` fails; headers a browser sends must be allowed by CORS (`AllowedHeaders`) | [Presigned URLs](https://developers.cloudflare.com/r2/api/s3/presigned-urls/), [CORS](https://developers.cloudflare.com/r2/buckets/cors/) |
| Expired presigned URL: `403 ExpiredRequest`, **without CORS headers** (the browser cannot read the body) | [CORS](https://developers.cloudflare.com/r2/buckets/cors/) |
| `HeadObject`, `GetObject` (with `Range`), `PutObject`, `DeleteObject`/`DeleteObjects` implemented; `HeadObject` ignores `Range`; no object lock, tagging, ACLs, SSE headers (SSE-C yes) | [S3 API compatibility](https://developers.cloudflare.com/r2/api/s3/api/) |
| Checksums: `CRC-64/NVME` supported for full objects; CRC32/CRC32C/SHA-1/SHA-256 only as composite (multipart) checksums | [S3 API compatibility](https://developers.cloudflare.com/r2/api/s3/api/) |
| Incomplete multipart uploads are aborted automatically after **7 days** by default; a lifecycle rule `AbortIncompleteMultipartUpload` (`DaysAfterInitiation`, optional prefix) changes that | [Upload objects](https://developers.cloudflare.com/r2/objects/upload-objects/), [Object lifecycles](https://developers.cloudflare.com/r2/buckets/object-lifecycles/) |
| API tokens: **Object Read & Write** can be limited to specific buckets; it works with the S3-compatible API only | [Authentication](https://developers.cloudflare.com/r2/api/tokens/) |
| Public access: a **custom domain** is the production option (WAF, caching, access controls); the `r2.dev` URL is **rate-limited and for development only** | [Public buckets](https://developers.cloudflare.com/r2/buckets/public-buckets/), [Limits](https://developers.cloudflare.com/r2/platform/limits/) |

What these pages **do not settle** (so this repository does not claim it): whether R2 rejects a body whose length differs from a **signed `Content-Length`** the way MinIO does, and the
exact error bodies. The adapter signs `Content-Length` anyway and **never relies on it**: `UploadService.completeProductImage` re-checks the stored size, content type and file signature.
`R2RealIntegrationTest.oversizedBodyIsRefusedBecauseContentLengthIsSigned` records the real answer on your bucket (section 7).

## 2. How uploads and downloads work

**Product image** (staff):
1. `POST /api/v1/admin/products/{id}/images/uploads`: type (`image/jpeg` or `image/png`) and size (1 byte to `R2_MAX_UPLOAD_SIZE_BYTES`) are validated, an upload intent is stored with a server-chosen
   temporary key `product-uploads/<productId>/<uploadId>.<ext>`, and a presigned PUT into the private uploads bucket is returned: signed headers `host`, **`content-type`** and **`content-length`**; no checksum headers (`WHEN_REQUIRED`).
2. The browser `PUT`s the file with the returned `Content-Type`.
3. `POST .../uploads/{uploadId}/complete`: size and stored type (`HEAD`), then the bytes are read and checked again (size, magic bytes), **decoded and re-encoded** to a metadata-free JPEG and written to the
   public bucket under a new random key `product-images/<productId>/<uuid>.jpg`. The image is attached, audited and the outbox event recorded in one transaction; the temporary object is deleted.
   A presigned URL stays usable until it expires: using it again only rewrites a temporary key that is never read after completion and is removed by the cleanup.

**WebP is not accepted, for product images or receipts.** No WebP decoder on the Java side met the requirement for images: the pure-Java reader (TwelveMonkeys 3.15.3) decoded a real lossless
WebP with transparency into wrong pixels. Receipt completion refuses WebP bytes whatever type was declared; WebP receipts stored earlier can still be downloaded.

**Receipt** (customer, proof of ownership on every call; [payments-manual.md](payments-manual.md)): ticket (`Idempotency-Key`) -> `PUT` to `receipt-uploads/<reservationId>/<uploadId>.<ext>` -> completion checks the
bytes against what was authorized (JPEG, PNG or PDF, magic bytes) and copies exactly those bytes to `payment-receipts/<reservationId>/<paymentId>/<receiptId>.<ext>`. An upload completes once.
**Receipt download:** after the ownership or staff check the API returns a presigned `GET` valid `ANA_MANUAL_PAYMENT_DOWNLOAD_URL_TTL` (default 60 s), served as the verified type with
`Cache-Control: no-store`. A staff link is recorded as `RECEIPT_VIEWED`. Anyone holding the link can read that one receipt until it expires.

**Removal and cleanup:** `DELETE .../images/{imageId}` deletes exactly that image's object. A scheduled job (`ana.upload.cleanup-interval`, default 15 min) expires uploads never completed
(`ana.upload.abandoned-after`, default 1 h after the URL expired), deletes their temporary objects, and deletes again the temporary object of completed or rejected uploads once their URL can no longer be used.
Storage failures surface as `503 storage_unavailable`; URLs, SDK messages and credentials are never logged.

## 3. Environment

| Variable | Meaning |
|---|---|
| `R2_ACCOUNT_ID` | Cloudflare account id; the endpoint is `https://<id>.r2.cloudflarestorage.com` |
| `R2_ENDPOINT` | optional full endpoint override (a local S3-compatible server, a Cloudflare jurisdiction endpoint such as EU) |
| `R2_BUCKET_NAME` | the public product-image bucket |
| `R2_UPLOADS_BUCKET_NAME` | private bucket for temporary uploads; unset = the receipts bucket; neither = uploads disabled |
| `R2_RECEIPTS_BUCKET_NAME` | private bucket for accepted receipts; unset = MonCash/NatCash cannot be offered |
| `ANA_MANUAL_PAYMENT_DOWNLOAD_URL_TTL` | lifetime of a receipt download link, default `60s` |
| `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY` | **secrets** of a token limited to these buckets (section 4). Never logged, never returned (`toString` redacts them, tested), never in a URL |
| `R2_PUBLIC_BASE_URL` | public origin the bucket is served from (section 6), no trailing slash needed |
| `R2_PRESIGNED_URL_EXPIRATION_SECONDS` | upload URL lifetime, default 600; 1 to 604 800 (the application refuses to start with another value when R2 is configured) |
| `R2_MAX_UPLOAD_SIZE_BYTES` | largest accepted image, default 5 242 880 (5 MiB) |

The R2 variables map onto `ana.storage.r2.*`, `ana.upload.*` and `ana.manual-payments.*`. **Only a complete set** (account or endpoint, bucket, both keys, public URL) creates the R2 adapter. Anything
less leaves uploads disabled; a half-set configuration is logged as an error naming the missing variables (never values) and, in profile `prod`, **stops the start-up**.

## 4. Create the buckets and a restricted token (once)
1. Cloudflare dashboard > R2 > **Create bucket**: the image bucket, a private receipts bucket and (recommended) a private uploads bucket. Only the image bucket ever gets a public domain.
2. R2 > **Manage API tokens**: permission **Object Read & Write**, **Apply to specific buckets only** = those buckets, optional IP restriction to the API hosts. Store the keys in the deployment's secret store. Do **not** use an account-wide admin token.
3. **Lifecycle backstop** on the bucket that receives temporary uploads: delete objects with prefix `product-uploads/` and `receipt-uploads/` after 1 day. **Scope the rules to those prefixes**: if the
   receipts bucket is also the uploads bucket, an unscoped rule would delete accepted receipts. Never add an expiry rule that covers `payment-receipts/` or `product-images/`.

   | Prefix | Bucket | Content | Expiry rule |
   |---|---|---|---|
   | `product-uploads/` | uploads | temporary | 1 day |
   | `receipt-uploads/` | uploads | temporary | 1 day |
   | `payment-receipts/` | receipts | accepted receipts | **none** |
   | `product-images/` | public images | published | **none** |
4. Use **separate buckets and a separate token** for automated checks (section 7).

## 5. CORS
The browser `PUT`s files to, and reads receipts from, `<account>.r2.cloudflarestorage.com`. Set this policy on the **uploads bucket** (PUT) and the **receipts bucket** (GET); one bucket doing both takes both methods:
```json
[
  {
    "AllowedOrigins": ["https://<storefront-origin>"],
    "AllowedMethods": ["PUT", "GET"],
    "AllowedHeaders": ["Content-Type"],
    "ExposeHeaders": ["ETag"],
    "MaxAgeSeconds": 3600
  }
]
```
Use the exact origin(s) of the web app, never `*`. The image bucket needs no CORS rule for uploads. The web build must name the same S3 origin in `NEXT_PUBLIC_UPLOAD_ORIGINS`
(CSP `connect-src`), e.g. `https://<account>.r2.cloudflarestorage.com` with path-style addressing. An **expired** URL answers 403 without CORS headers, so the browser reports a generic network error.

## 6. Public reads
Decision and alternatives: [ADR 0014](adr/0014-cloudflare-r2-object-storage.md). Summary: serve images from a **custom domain** attached to the bucket (R2 > bucket > Settings > Public access >
Connect domain; the domain's DNS must be on Cloudflare), set `R2_PUBLIC_BASE_URL=https://<images-domain>`. `r2.dev` is acceptable only on a development bucket (rate limited, no caching/WAF).
The business must choose the actual domain name (**open decision**); no domain is invented here. Product photos need no presigned GET: they are public catalog content. Receipts are the opposite: private, presigned GET only.

## 7. Verification

| What | How | State |
|---|---|---|
| Presign: host, path/virtual-host style, region `auto`, `X-Amz-Expires`, signed `content-type` + `content-length`, no checksum parameters, no secret in the URL | `R2PresignTest` (local computation) | automated |
| PUT/HEAD/ranged GET/DELETE and presigned GET over real HTTP: wrong or missing type, wrong size, expired URL, tampered or swapped key, unsigned access refused, a download link cannot write | `R2StorageMinioIntegrationTest` against **MinIO** | automated. **S3-compatible (MinIO), NOT real Cloudflare R2** |
| Product images end to end: private temporary key, new public key, re-use of the upload URL cannot change the published image, rejection, authorization | `AdminProductImageApiIntegrationTest` (MinIO) | automated. **MinIO, not R2** |
| Receipts end to end: ticket/PUT/complete, one completion per upload, isolation between reservations, short-lived download, staff view audit | `ManualPaymentApiIntegrationTest` (MinIO) | automated. **MinIO, not R2** |
| Abandoned upload cleanup | `R2AbandonedUploadCleanupIntegrationTest` (MinIO), `UploadCleanupIntegrationTest` | automated. **MinIO, not R2** |
| Bucket choice and refusal of the public bucket | `StagingStorageConfigTest` | automated |
| **Real R2**: signed headers, expiry, private access, presigned GET, deletion, key isolation, CORS, public domain | `R2RealIntegrationTest`, opt-in, see below | **PENDING**: not run (no test-bucket credentials were provided) |

Run the real check against a dedicated **non-production, private test bucket** with a restricted token (it writes under `ana-depot-integration-test/<uuid>/` and deletes what it wrote). `R2_TEST_ORIGIN` adds the CORS check; `R2_PUBLIC_BASE_URL` adds the public-domain check (only if the test bucket has one):
```bash
R2_TEST_ENABLED=true R2_ACCOUNT_ID=... R2_BUCKET_NAME=... R2_ACCESS_KEY_ID=... R2_SECRET_ACCESS_KEY=... \
R2_TEST_ORIGIN=https://<storefront-origin> mvn test -Dtest=R2RealIntegrationTest
```
Record the date and the outcome of `oversizedBodyIsRefusedBecauseContentLengthIsSigned` here when you run it.

**Manual checklist before the first production upload**
- [ ] image, uploads and receipts buckets created; only the image bucket has a public domain; token limited to them; secrets only in the secret store
- [ ] CORS saved with the exact web origin on the private buckets; a browser upload from the admin UI and a receipt upload succeed, another origin fails
- [ ] lifecycle rules scoped to `product-uploads/` and `receipt-uploads/`
- [ ] `NEXT_PUBLIC_UPLOAD_ORIGINS` set in the web build
- [ ] custom domain connected; `R2_PUBLIC_BASE_URL` set; an uploaded image loads in the storefront; an object that is not an image of ours is not listed anywhere
- [ ] lifecycle rule for incomplete multipart uploads present (default 7 days; this application never starts a multipart upload, so this is hygiene for other tools, e.g. `rclone`)
- [ ] `R2RealIntegrationTest` run on a test bucket and its results written above
- [ ] quota/alerts configured in Cloudflare; token rotation date noted
- [ ] a staff member uploads, reorders and deletes an image through the admin UI; the object is gone from the bucket after delete

## 8. Releasing the private-upload version over the previous one

Rehearsed locally with the previous API build and MinIO (not R2): upgrade, key revocation, rollback of the application, roll-forward, and a failing V29.

**Before the release**
1. Create the private uploads and receipts buckets; apply CORS (section 5) and the lifecycle rules (section 4).
2. Create a **new** R2 token limited to the image, uploads and receipts buckets.
3. Take a database backup or note the point-in-time restore target.
4. Build the web app with `NEXT_PUBLIC_UPLOAD_ORIGINS` set, then check the build and the buckets:
   `EXPECT_API=… EXPECT_SITE=… EXPECT_SUPABASE=… EXPECT_ASSETS=… EXPECT_UPLOAD=https://<account-id>.r2.cloudflarestorage.com EXPECT_UPLOAD_BUCKETS=<uploads>,<receipts> node scripts/verify-deployment.mjs --live`

**Release**
1. Deploy the API with the new token and the bucket variables. Flyway applies V29 at start.
2. Deploy the web app in the same window. The two versions do not accept each other's receipt calls.
3. When no instance of the previous API is running, **delete the old R2 token**. Until then, upload URLs it issued can still write into the public bucket (up to their 10-minute life).
4. Check: an upload URL issued before the release is refused (403); an image upload, a receipt upload and a receipt view work.

**Recovery**
* **V29 fails:** it runs in one transaction. The database stays at V28 and the new API does not start. Remove the cause and start again; no `flyway repair`.
* **The new application misbehaves:** redeploy the previous API and web **without touching the database**; the previous API runs on the V29 schema. Keep the **new** token (the old one is gone). Roll forward later the same way.
* Never write a down-migration or edit V29 once it has been applied anywhere.
* After a rollback the previous behaviour returns, including the weakness this release closes; treat it as temporary.
