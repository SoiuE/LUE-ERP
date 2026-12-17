ALTER TABLE warehouse_goods_stock_documents
 MODIFY document_type ENUM('RECEIPT','PUTAWAY','MOVE','OUTBOUND','FULFILLMENT_OUTBOUND','EXCEPTION') NOT NULL;
ALTER TABLE warehouse_goods_stock_flows
 MODIFY flow_type ENUM('RECEIPT','PUTAWAY_OUT','PUTAWAY_IN','MOVE_OUT','MOVE_IN','OUTBOUND','FULFILLMENT_OUTBOUND','EXCEPTION_OUT','EXCEPTION_IN') NOT NULL,
 ADD abnormal_delta DECIMAL(18,4) NOT NULL DEFAULT 0;

CREATE TABLE exception_actions (
 document_id BIGINT PRIMARY KEY,
 request_key VARCHAR(90) NOT NULL UNIQUE,
 origin_kind VARCHAR(12) NOT NULL,
 origin_id BIGINT NOT NULL,
 destination VARCHAR(10) NOT NULL,
 source_code VARCHAR(600) NOT NULL,
 target_code VARCHAR(80) NOT NULL,
 reference_no VARCHAR(120) NOT NULL,
 remaining DECIMAL(18,4) NOT NULL,
 FOREIGN KEY(document_id) REFERENCES warehouse_goods_stock_documents(id),
 INDEX(origin_kind,origin_id),
 CHECK (remaining>=0)
);
INSERT INTO permissions(code,name,type) VALUES ('warehouse.exceptions.process','异常品处理','API');
INSERT IGNORE INTO role_permissions(role_id,permission_id)
 SELECT r.id,p.id FROM roles r JOIN permissions p ON p.code='warehouse.exceptions.process' WHERE r.code='ADMIN';
