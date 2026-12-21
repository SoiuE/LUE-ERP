CREATE TABLE source_suppliers (
 candidate_id BIGINT PRIMARY KEY,
 supplier_id BIGINT,
 revision BIGINT NOT NULL,
 FOREIGN KEY(candidate_id) REFERENCES selection_candidates(id),
 FOREIGN KEY(supplier_id) REFERENCES suppliers(id)
);
CREATE TABLE source_supplier_history (
 candidate_id BIGINT NOT NULL,
 revision BIGINT NOT NULL,
 supplier_id BIGINT,
 changed_by BIGINT NOT NULL,
 changed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY(candidate_id,revision),
 FOREIGN KEY(candidate_id) REFERENCES selection_candidates(id),
 FOREIGN KEY(supplier_id) REFERENCES suppliers(id),
 FOREIGN KEY(changed_by) REFERENCES users(id)
);
INSERT INTO permissions(code,name,type) VALUES ('purchase.source.bind','维护选品来源供应商','API');
INSERT INTO role_permissions(role_id,permission_id)
 SELECT r.id,p.id FROM roles r JOIN permissions p ON p.code='purchase.source.bind' WHERE r.code='ADMIN';
