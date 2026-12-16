-- Leave conflicts unassigned for manual review. Never change another bin's barcode.
UPDATE warehouse_locations l
LEFT JOIN warehouse_locations other
  ON other.warehouse_id=l.warehouse_id AND other.scan_code=l.location_code AND other.id<>l.id
SET l.scan_code=l.location_code
WHERE (l.scan_code IS NULL OR TRIM(l.scan_code)='') AND other.id IS NULL;
