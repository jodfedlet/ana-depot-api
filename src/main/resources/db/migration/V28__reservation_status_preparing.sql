-- Orders may now be in a PREPARING step between CONFIRMED and READY_FOR_PICKUP (optional: CONFIRMED can still go straight to ready).
-- Only the allowed-values check changes; existing rows and the append-only history are untouched.
alter table reservations drop constraint reservations_status_check;
alter table reservations add constraint reservations_status_check
    check (status in ('PENDING_REVIEW', 'CONFIRMED', 'PREPARING', 'REJECTED', 'READY_FOR_PICKUP', 'COLLECTED', 'CANCELLED', 'EXPIRED'));
