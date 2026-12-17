ALTER TABLE warehouse_locations
  ADD COLUMN capacity_qty DECIMAL(18,4) NULL,
  ADD CONSTRAINT chk_positive_bin_capacity CHECK (capacity_qty IS NULL OR capacity_qty > 0);
