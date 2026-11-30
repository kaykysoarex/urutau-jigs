CREATE TABLE manufacturing_guard (
    id INTEGER PRIMARY KEY
);

INSERT INTO manufacturing_guard (id) VALUES (1);

CREATE TABLE manufacturing_operation (
    sequence_number BIGINT AUTO_INCREMENT PRIMARY KEY,
    id VARCHAR(36) NOT NULL UNIQUE,
    actor VARCHAR(120) NOT NULL,
    origin VARCHAR(16) NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    created_at DATETIME(6) NOT NULL
);

CREATE TABLE manufacturing_entry (
    id VARCHAR(36) PRIMARY KEY,
    operation_id VARCHAR(36) NOT NULL,
    line_number INTEGER NOT NULL,
    original_id VARCHAR(36),
    revision_number INTEGER NOT NULL,
    variant_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    model_name VARCHAR(120) NOT NULL,
    weight_grams INTEGER NOT NULL,
    color_code VARCHAR(16) NOT NULL,
    departure_event BIGINT NOT NULL,
    previous_quantity INTEGER NOT NULL,
    new_quantity INTEGER NOT NULL,
    quantity_delta INTEGER NOT NULL,
    observation VARCHAR(500),
    CONSTRAINT uq_manufacturing_line UNIQUE (operation_id, line_number),
    CONSTRAINT fk_manufacturing_operation FOREIGN KEY (operation_id) REFERENCES manufacturing_operation(id),
    CONSTRAINT fk_manufacturing_lot FOREIGN KEY (original_id) REFERENCES manufacturing_entry(id),
    CONSTRAINT fk_manufacturing_variant FOREIGN KEY (variant_id) REFERENCES catalog_variant(id),
    CONSTRAINT fk_manufacturing_product FOREIGN KEY (product_id) REFERENCES catalog_product(id),
    CONSTRAINT ck_manufacturing_delta CHECK (previous_quantity >= 0 AND new_quantity >= 0
        AND quantity_delta = new_quantity - previous_quantity AND quantity_delta <> 0),
    CONSTRAINT ck_manufacturing_original CHECK (original_id IS NOT NULL OR previous_quantity = 0 AND new_quantity > 0)
);

CREATE INDEX idx_manufacturing_variant ON manufacturing_entry (variant_id, departure_event);
CREATE UNIQUE INDEX idx_manufacturing_original ON manufacturing_entry (original_id, revision_number);
CREATE INDEX idx_manufacturing_time ON manufacturing_operation (created_at, id);
CREATE INDEX idx_manufacturing_actor ON manufacturing_operation (actor, created_at);
CREATE INDEX idx_manufacturing_quote_variant ON commercial_quote_item (variant_id, quote_id);
