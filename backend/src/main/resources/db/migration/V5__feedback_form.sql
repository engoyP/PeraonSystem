ALTER TABLE quality_ticket
    ADD COLUMN occurred_on date,
    ADD COLUMN specification text,
    ADD COLUMN customer_contact text,
    ADD COLUMN feedback_channel text,
    ADD COLUMN inspection_quantity integer CHECK (inspection_quantity > 0),
    ADD COLUMN defective_quantity integer CHECK (defective_quantity >= 0 AND defective_quantity <= inspection_quantity),
    ADD COLUMN containment_owner_id bigint REFERENCES app_user(id),
    ADD COLUMN containment_due_date date,
    ADD COLUMN loss_amount numeric(14,2) CHECK (loss_amount >= 0),
    ADD COLUMN archive_route text CHECK (archive_route IN ('OUTSIDE_RESPONSIBILITY','SUBMIT_ARCHIVE'));

ALTER TABLE quality_ticket DROP CONSTRAINT quality_ticket_status_check,
    ADD CHECK (status IN ('WAITING_ACCEPTANCE','SUPPLEMENT','CONFIRMATION','RESPONSIBILITY','IMPROVEMENT','ARCHIVE_REVIEW','CLOSED'));

CREATE TABLE quality_problem (
    ticket_id bigint NOT NULL REFERENCES quality_ticket(id),
    position integer NOT NULL CHECK (position BETWEEN 1 AND 15),
    categories text[] NOT NULL CHECK (cardinality(categories) > 0),
    description text NOT NULL,
    other_category text,
    PRIMARY KEY (ticket_id,position)
);

INSERT INTO dictionary_entry(kind,code,label) VALUES
    ('category','MACHINING','加工不良'), ('category','ASSEMBLY','错漏装')
ON CONFLICT (kind,code) DO NOTHING;
