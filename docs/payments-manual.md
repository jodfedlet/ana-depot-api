# MonCash and NatCash (manual payment)

Customers can reserve and pay later, or pay outside Ana Dépôt with MonCash or NatCash and send a receipt. Ana Dépôt does not call MonCash or NatCash. A receipt never confirms a payment. Confirmation is an explicit action by an Owner or a Manager.

Cash at pickup and Stripe Checkout are unchanged. HTG and USD are never converted. The amount due is the reservation total in the order's currency.

## Data (migration V25)

* `payment_method_settings` — one row per method (`MONCASH`, `NATCASH`): canonical recipient phone, enabled flag, version. An enabled row must hold a phone matching `^\+509[2-9][0-9]{7}$`.
* `manual_payments` — at most one live payment per reservation. The recipient phone is a snapshot taken when the instructions are issued. Later changes to the store number do not rewrite it. Confirmation stores the actor, the time, the verified amount and currency, and the ledger payment id.
* `manual_payment_receipts` — immutable. The storage key stays in this table and is never returned by the API. The same file hash cannot be stored twice on one payment.
* `manual_payment_events` — immutable history of instructions, receipt, review, confirmation, rejection and resubmission.
* `staff_alerts` — in-app alerts for the reservation audience or the payment-verification audience. A dedupe key prevents a second alert for the same fact.

`payments.payment_method` also allows `MONCASH` and `NATCASH`. Row-level security is enabled on the new tables. The application uses its own role; these tables are not a public Data API.

There is no `NOT_REQUIRED` row. A reservation with no manual payment is reported as `payment: null` on the customer status call. The UI labels that absence "not required".

## Phone numbers

Accepted examples: `+509 3712 3456`, `00509-3712-3456`, `509 37123456`, `(509) 3712-3456`, local `3712 3456`. Spaces, hyphens, dots and parentheses are ignored. The stored form is `+509XXXXXXXX`. Another country code, a short number, or letters are refused. The number appears only in the owner's settings and in the instructions of that payment. Public payment options list method names and never a phone.

## When a method is offered

A method is offered only when it is enabled, it has a canonical phone, private receipt storage is configured, and pickup is open. The public `GET /api/v1/store/payment-options` field `manualMethods` is that list (`MONCASH`, `NATCASH`, or empty). The reservation endpoint checks the same rule again. A hidden method cannot be selected by sending it in the body.

Receipt storage is a private bucket (`ana.manual-payments.receipts-bucket` / `R2_RECEIPTS_BUCKET_NAME`) on the same R2 account as product images. It must be a different bucket. There is no public URL; a receipt is read only through a short-lived presigned link issued after the ownership or staff check. Uploads arrive in a private temporary bucket ([storage-r2.md](storage-r2.md)). An empty bucket name, or incomplete R2 credentials, keeps every method off (`receipt_storage_not_configured`). JPEG, PNG and PDF are accepted (WebP is refused by content), up to `ana.manual-payments.max-receipt-bytes` (default 5 MiB). The declared type must match the file bytes.

## Customer API

Ownership is the reservation lookup rule: reference plus phone, or the signed-in owner. An unknown reference, a wrong phone and someone else's reservation are the same `404 reservation_not_found`. The phone is sent in the body, never in the URL.

`POST /api/v1/reservations` may include `paymentMethod` `MONCASH` or `NATCASH`. Omit it, or send nothing, to reserve and pay at pickup.

`POST /api/v1/reservations/{reference}/manual-payment/status` with `{ "phone": "…" }` when the caller is a guest. `payment` is null for reservation only. Otherwise it returns the method, status, exact amount and currency, the snapshotted recipient phone, whether a receipt can be sent, the rejection reason when one was written for the customer, and the history. No staff name is included.

Sending a receipt takes three steps; the file never passes through the API.

1. `POST /api/v1/reservations/{reference}/manual-payment/receipt/uploads` body `{ "phone", "contentType", "sizeBytes" }`, header `Idempotency-Key` required -> `201` `{ "uploadId", "contentType", "sizeBytes", "upload": { "url", "method", "headers", "expiresAt" } | null }`. Refused when the payment does not take a receipt (`invalid_status`, `receipt_limit_reached`, `reservation_closed`) or the type or size is not allowed (field `file`). `upload` is `null` when the same request names an upload already completed.
2. The browser `PUT`s the file to `upload.url` with `upload.headers`.
3. `POST .../manual-payment/receipt/uploads/{uploadId}/complete` body `{ "phone" }` -> `201` with the payment, now `RECEIPT_SUBMITTED`. It does not confirm the payment and does not post money. The bytes that arrived are checked (`file` / `content_mismatch`, `too_large`), the same file cannot be submitted twice (`receipt_duplicate`), and a rejected upload is spent (`upload_not_pending`). `upload_missing` means nothing has arrived yet: send the file and complete again. Repeating a successful completion changes nothing. Another reservation's upload is `404`.

`POST /api/v1/reservations/{reference}/manual-payment/receipts/{receiptId}/download-url` body `{ "phone" }` -> `{ "url", "contentType", "expiresAt" }` for the owner's own receipt, valid about a minute. The response is not cached and contains no storage credentials.

## Administration

Settings (`SETTINGS_MANAGE`, Owner), under store settings in the UI. The old address `/admin/payment-methods` redirects there and is not in the sidebar.

* `GET /api/v1/admin/settings/payment-methods`
* `PUT /api/v1/admin/settings/payment-methods/{method}` body `{ "phone", "enabled", "version" }`. A blank phone keeps the stored number. Enabling without a valid number is refused (`phone` / `required` or `invalid`).
* `DELETE /api/v1/admin/settings/payment-methods/{method}?version=` clears the number and disables the method. Payments already issued keep their snapshot.

Verification (`PAYMENTS_VERIFY`, Owner and Manager). Counter staff receive `403`.

* `GET /api/v1/admin/manual-payments` filters `status` (comma-separated), `method`, `q` (reference), `requiresAttention`, `reservationId`, `page`, `size`.
* `GET /awaiting-count`, `GET /{id}`.
* `POST /{id}/receipts/{receiptId|current}/download-url` -> `{ "url", "contentType", "expiresAt" }`, a short-lived link; every link issued is recorded as `RECEIPT_VIEWED`. No `Idempotency-Key`.
* `POST /{id}/start-review`, `/confirm` `{ "amount", "currency" }` (must equal the amount due), `/reject` `{ "reason", "allowResubmission" }`, `/request-resubmission` `{ "reason" }`.

Every decision requires `Idempotency-Key`. The actor is the verified staff identity, never a field in the body. A reason is required to reject or to ask for another receipt (1 000 characters at most). Confirmation without a current receipt is refused. Confirming twice, or confirming a rejected payment, is refused. The ledger posting and the confirmation commit in one transaction.

Confirmation does not replace the reservation review. The reservation stays on its existing path (accept, then ready for pickup). The confirmed amount is the ledger payment, so the balance can be settled. A rejection does not cancel the reservation. Cancelling a reservation does not delete the payment row: an open payment is cancelled, and a payment that already has a receipt or is confirmed is flagged for staff attention.

## Statuses

`AWAITING_PAYMENT`, `RECEIPT_SUBMITTED`, `UNDER_REVIEW`, `CONFIRMED`, `REJECTED`, `RESUBMISSION_REQUIRED`, `CANCELLED`.

A receipt can be sent while the payment is awaiting payment, or after a rejection that allows another receipt, or after a resubmission request, and only while the reservation is still open (`PENDING_REVIEW`, `CONFIRMED`, `READY_FOR_PICKUP`). At most five receipts.

## Notifications

Created inside the business transaction, then delivered by the existing outbox. A delivery failure does not roll back the payment. Log mode writes a file and records `CAPTURED`, never `SENT`. Retry and dedupe use the existing notification queue. Staff alerts use a dedupe key.

**Staff alerts (in-app).** `GET /api/v1/admin/alerts?onlyOpen=true&page=&size=`, `GET /api/v1/admin/alerts/count`, `POST /api/v1/admin/alerts/{id}/acknowledge`, `POST /api/v1/admin/alerts/acknowledge-all`. Any active team member may call them, but receives only the audience their permissions allow: reservation alerts need `RESERVATIONS`, payment alerts need `PAYMENTS_VERIFY` (so counter staff never see payment alerts and cannot acknowledge them). An alert is a shared to-do: the first acknowledgement closes it for the team. It holds a reservation reference and a type code only; the web application translates it (French, Haitian Creole). There is no staff e-mail: no staff mail channel exists or is configured.

| Event | Customer e-mail | Staff alert |
|---|---|---|
| Reservation created | existing reservation message | `RESERVATION_NEW` |
| MonCash / NatCash instructions | `MANUAL_PAYMENT_INSTRUCTIONS` | `PAYMENT_REQUIRED` |
| Receipt submitted | `MANUAL_PAYMENT_RECEIPT_SUBMITTED` | `RECEIPT_SUBMITTED` |
| Corrected receipt | same receipt message | `RECEIPT_RESUBMITTED` |
| Review started | `MANUAL_PAYMENT_UNDER_REVIEW` | — |
| Confirmed | existing payment-received message, from the ledger posting | `PAYMENT_NEEDS_ATTENTION` only if the reservation had already ended |
| Rejected, with the reason | `MANUAL_PAYMENT_REJECTED` | — |
| Another receipt requested | `MANUAL_PAYMENT_RESUBMISSION_REQUESTED` | — |
| Reservation accepted, rejected, ready, or cancelled | existing reservation messages | customer cancellation: `RESERVATION_CANCELLED_BY_CUSTOMER` |

Templates: `templates/email/html|text/manual-payment-instructions|receipt|review|rejected|resubmission`, French and Haitian Creole, with the reference and the next step. The recipient phone is included only in the instruction message.

## Storefront

Checkout shows "reserve only" plus each offered method. If none is offered, the page stays the reservation-only page and still says MonCash and NatCash are not accepted as a charge made by Ana Dépôt. After a manual choice, the confirmation and tracking pages show the reference, method, snapshotted number, exact amount and currency, the external-app steps, and the receipt form. The customer cannot edit the amount.
