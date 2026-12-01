CREATE TABLE orders (
    order_id varchar(128) PRIMARY KEY,
    state varchar(32) NOT NULL CHECK (state IN ('CREATED', 'PAYMENT_AUTHORISED', 'PAID')),
    payment_id varchar(128) UNIQUE,
    currency varchar(3) CHECK (currency ~ '^[A-Z]{3}$'),
    captured_amount numeric(18, 2) NOT NULL CHECK (captured_amount >= 0),
    CONSTRAINT order_state_consistent CHECK (
        (state = 'CREATED' AND payment_id IS NULL AND currency IS NULL AND captured_amount = 0)
        OR (state = 'PAYMENT_AUTHORISED' AND payment_id IS NOT NULL AND currency IS NOT NULL AND captured_amount = 0)
        OR (state = 'PAID' AND payment_id IS NOT NULL AND currency IS NOT NULL AND captured_amount > 0)
    )
);

CREATE TABLE payments (
    payment_id varchar(128) PRIMARY KEY,
    order_id varchar(128) NOT NULL UNIQUE REFERENCES orders(order_id),
    state varchar(32) NOT NULL CHECK (state IN ('AUTHORISED', 'CAPTURED')),
    currency varchar(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    authorised_amount numeric(18, 2) NOT NULL CHECK (authorised_amount > 0),
    captured_amount numeric(18, 2) NOT NULL CHECK (captured_amount >= 0 AND captured_amount <= authorised_amount),
    UNIQUE (payment_id, order_id),
    CONSTRAINT payment_state_consistent CHECK (
        (state = 'AUTHORISED' AND captured_amount = 0)
        OR (state = 'CAPTURED' AND captured_amount = authorised_amount)
    )
);

-- The deferred reverse link permits inserting a payment and linking its order in one transaction.
ALTER TABLE orders ADD CONSTRAINT order_payment_same_order
    FOREIGN KEY (payment_id, order_id) REFERENCES payments(payment_id, order_id)
    DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE processed_events (
    event_id uuid PRIMARY KEY,
    event_type text NOT NULL,
    -- Text retains nanoseconds and the complete Instant range for identity comparison.
    event_timestamp text NOT NULL,
    -- JSON text preserves numeric node types/scale when reconstructing the accepted envelope.
    payload text NOT NULL CHECK (payload IS JSON OBJECT WITH UNIQUE KEYS),
    order_id varchar(128) NOT NULL REFERENCES orders(order_id)
);
CREATE INDEX processed_events_order_id_idx ON processed_events(order_id);
