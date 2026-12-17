-- Keep the original rows and IDs. Unmapped or inconsistent bins remain visible for review.
CREATE SQL SECURITY INVOKER VIEW warehouse_location_policy AS
SELECT l.*, a.node_code AS zone_code,
       CASE
         WHEN a.node_code='RC' AND l.location_type='PRIMARY_PICK' THEN 'GOODS'
         WHEN a.node_code='BH' AND l.location_type='STORAGE' THEN 'GOODS'
         WHEN a.node_code='DS' AND l.location_type='PENDING_PUTAWAY' THEN 'PENDING'
         WHEN a.node_code IN ('PT','CC','TG','TT') AND l.location_type='QUARANTINE' THEN 'EXCEPTION'
         WHEN a.node_code='BC' AND l.location_type='STORAGE' THEN 'PACKAGE'
         ELSE 'REVIEW'
       END AS bin_use
FROM warehouse_locations l
LEFT JOIN warehouse_location_nodes v ON v.id=l.level_id AND v.node_kind='LEVEL'
LEFT JOIN warehouse_location_nodes s ON s.id=v.parent_id AND s.node_kind='SHELF'
LEFT JOIN warehouse_location_nodes a ON a.id=s.parent_id AND a.node_kind='AREA' AND a.warehouse_id=l.warehouse_id;
