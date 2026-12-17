CREATE TABLE wrong_deliveries (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 batch_no VARCHAR(32) NOT NULL UNIQUE,
 order_item_id BIGINT NOT NULL,
 warehouse_id BIGINT NOT NULL,
 location_id BIGINT NOT NULL,
 location_code VARCHAR(80) NOT NULL,
 quantity DECIMAL(18,4) NOT NULL,
 description VARCHAR(500) NOT NULL,
 received_by BIGINT NOT NULL,
 created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
 tracking_no VARCHAR(100),
 returned_by BIGINT,
 returned_at TIMESTAMP NULL,
 FOREIGN KEY(order_item_id) REFERENCES purchase_order_items(id),
 FOREIGN KEY(warehouse_id,location_id) REFERENCES warehouse_locations(warehouse_id,id),
 CHECK(quantity>0)
);
