ALTER TABLE exception_actions
  ADD tracking_no VARCHAR(100),
  ADD exchange_expected BOOLEAN NOT NULL DEFAULT FALSE,
  ADD receipt_link BIGINT NULL,
  ADD FOREIGN KEY (receipt_link) REFERENCES purchase_receipts(id);

UPDATE exception_actions e JOIN warehouse_goods_stock_documents d ON d.id=e.document_id
SET e.receipt_link=d.purchase_receipt_id WHERE d.purchase_receipt_id IS NOT NULL;

CREATE TABLE wrong_delivery_replacements (
 receipt_id BIGINT PRIMARY KEY,
 wrong_id BIGINT NOT NULL,
 tracking_no VARCHAR(100) NOT NULL,
 FOREIGN KEY (receipt_id) REFERENCES purchase_receipts(id),
 FOREIGN KEY (wrong_id) REFERENCES wrong_deliveries(id)
);
