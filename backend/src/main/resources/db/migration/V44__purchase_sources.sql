CREATE TABLE purchase_item_sources (
 item_id BIGINT PRIMARY KEY,
 candidate_id BIGINT NOT NULL,
 source_url VARCHAR(2048) NOT NULL,
 specification VARCHAR(300) NOT NULL,
 quoted_price DECIMAL(16,4) NOT NULL,
 purchase_unit VARCHAR(32) NOT NULL,
 pieces INT,
 piece_unit VARCHAR(16),
 FOREIGN KEY(item_id) REFERENCES purchase_order_items(id),
 FOREIGN KEY(candidate_id) REFERENCES selection_candidates(id)
);
