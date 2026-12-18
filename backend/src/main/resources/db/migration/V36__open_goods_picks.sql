-- Physical stock remains in its source until dispatch handoff.
CREATE SQL SECURITY INVOKER VIEW open_goods_picks AS
SELECT p.warehouse_id,t.warehouse_goods_id,p.location_id,
       SUM(p.picked_qty-p.shipped_qty) held
FROM fulfillment_goods_picks p
JOIN fulfillment_goods_tasks t ON t.id=p.task_id
JOIN fulfillment_dispatch_items i ON i.id=t.dispatch_item_id
JOIN fulfillment_dispatches d ON d.id=i.dispatch_id
WHERE d.status IN ('PICKING','PICKED')
GROUP BY p.warehouse_id,t.warehouse_goods_id,p.location_id;
