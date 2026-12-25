-- Fare split: one member books the cab and pays; everyone else pays them back over UPI.
-- RidePool never holds money: we record who owes what and hand out UPI deep links.

-- The payee's UPI ID (VPA), e.g. asha@okaxis. Shared only with co-riders of a booked group.
ALTER TABLE users ADD COLUMN upi_id text CHECK (upi_id ~ '^[A-Za-z0-9._-]{2,200}@[A-Za-z][A-Za-z0-9]{1,63}$');

ALTER TABLE ride_groups
    ADD COLUMN booked_by        uuid REFERENCES users(id),
    ADD COLUMN total_fare_paise bigint CHECK (total_fare_paise > 0),
    ADD COLUMN booked_at        timestamptz,
    ADD CONSTRAINT ck_booking_complete CHECK ((booked_by IS NULL) = (total_fare_paise IS NULL));

-- One share per rider. The payer's own share is recorded as paid at booking time.
ALTER TABLE fare_splits
    ADD COLUMN seats     int NOT NULL DEFAULT 1 CHECK (seats BETWEEN 1 AND 4),
    ADD COLUMN marked_by uuid REFERENCES users(id);   -- who marked it paid: the rider or the payer
