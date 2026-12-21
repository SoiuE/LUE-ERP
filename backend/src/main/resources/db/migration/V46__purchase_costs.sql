CREATE TABLE purchase_charges (
 order_id BIGINT PRIMARY KEY,
 freight DECIMAL(18,4) NOT NULL,
 extra DECIMAL(18,4) NOT NULL,
 basis ENUM('VALUE','QUANTITY','WEIGHT') NOT NULL,
 FOREIGN KEY(order_id) REFERENCES purchase_orders(id)
);
CREATE TABLE purchase_charge_lines (
 item_id BIGINT PRIMARY KEY,
 weight_g DECIMAL(12,3),
 allocated DECIMAL(20,4) NOT NULL DEFAULT 0,
 FOREIGN KEY(item_id) REFERENCES purchase_order_items(id)
);
CREATE TABLE receipt_charges (
 receipt_id BIGINT PRIMARY KEY,
 applied DECIMAL(20,4) NOT NULL,
 FOREIGN KEY(receipt_id) REFERENCES purchase_receipts(id)
);
