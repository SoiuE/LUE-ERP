INSERT INTO permissions(code,name,type) VALUES ('sku.cost.preview','SKU 货品与包材成本试算','API');
INSERT INTO role_permissions(role_id,permission_id)
 SELECT r.id,p.id FROM roles r JOIN permissions p ON p.code='sku.cost.preview' WHERE r.code='ADMIN';
