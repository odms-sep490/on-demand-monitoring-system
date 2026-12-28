-- On-Demand 3-Tier Pricing schema extensions and default policy rules.
ALTER TABLE order_checklist_items
    ADD COLUMN IF NOT EXISTS service_code_snapshot varchar(60),
    ADD COLUMN IF NOT EXISTS object_area_m2_snapshot numeric(19, 3),
    ADD COLUMN IF NOT EXISTS terrain_type_snapshot varchar(30);

-- Raise starter minimum order value on the default active policy to cover one minimum flight dispatch.
UPDATE pricing_policies
SET minimum_price = 500000
WHERE status = 'ACTIVE'
  AND name = 'Chính sách giá mặc định'
  AND minimum_price < 500000;

-- Ensure On-Demand Tier 1/2/3 rules exist on every ACTIVE policy without breaking historical policies.
INSERT INTO pricing_rules (
    id, policy_id, category, calculation_type, rule_key, description,
    min_value, max_value, fixed_amount, base_amount, percentage, unit_size, multiplier,
    pricing_profile, checklist_definition_id, media_component, included_quantity, rounding_mode,
    priority, enabled, created_at, version
)
SELECT
    gen_random_uuid()::text, p.id, v.category, v.calc_type, v.rule_key, v.description,
    NULL, NULL, v.fixed_amount, NULL, v.percentage, NULL, v.multiplier,
    v.pricing_profile, NULL, v.media_component, v.included_qty, NULL,
    v.priority, true, now(), 0
FROM pricing_policies p
CROSS JOIN (VALUES
    ('RESOURCE', 'FIXED', 'DISPATCH_BASE', 'Phí huy động & chuẩn bị đội bay On-Demand', 300000::numeric, NULL::numeric, NULL::numeric, NULL::varchar, NULL::varchar, NULL::int, 100),
    ('CONDITION', 'PERCENT_OF_BASE', 'URGENT_SLA', 'Phụ phí đặt bay gấp (< 3 ngày)', NULL::numeric, 20::numeric, NULL::numeric, NULL::varchar, NULL::varchar, NULL::int, 101),
    ('DISCOUNT', 'FIXED', 'MULTI_OBJECT_CONSOLIDATION', 'Ưu đãi gộp thêm đối tượng trong cùng đơn', 150000::numeric, NULL::numeric, NULL::numeric, NULL::varchar, NULL::varchar, NULL::int, 102),
    ('TERRAIN', 'MULTIPLIER', 'URBAN_OBSTACLE', 'Khu vực đô thị / công trình nhiều vật cản', NULL::numeric, NULL::numeric, 1.2::numeric, NULL::varchar, NULL::varchar, NULL::int, 103),
    ('TERRAIN', 'MULTIPLIER', 'FOREST_MOUNTAIN', 'Khu vực rừng cây / địa hình đồi núi', NULL::numeric, NULL::numeric, 1.35::numeric, NULL::varchar, NULL::varchar, NULL::int, 104),
    ('TERRAIN', 'MULTIPLIER', 'HIGH_VOLTAGE_WATER', 'Khu vực hạ tầng năng lượng / mặt nước / điện cao thế', NULL::numeric, NULL::numeric, 1.4::numeric, NULL::varchar, NULL::varchar, NULL::int, 105),
    ('RESOURCE', 'MULTIPLIER', 'SENSOR_RGB', 'Thiết bị camera RGB tiêu chuẩn', NULL::numeric, NULL::numeric, 1.0::numeric, NULL::varchar, NULL::varchar, NULL::int, 106),
    ('RESOURCE', 'MULTIPLIER', 'SENSOR_ZOOM_RTK', 'Thiết bị Zoom / RTK độ chính xác cao', NULL::numeric, NULL::numeric, 1.25::numeric, NULL::varchar, NULL::varchar, NULL::int, 107),
    ('RESOURCE', 'MULTIPLIER', 'SENSOR_THERMAL', 'Cảm biến nhiệt (Thermal / IR)', NULL::numeric, NULL::numeric, 1.6::numeric, NULL::varchar, NULL::varchar, NULL::int, 108),
    ('RESOURCE', 'MULTIPLIER', 'SENSOR_LIDAR_MULTI', 'Cảm biến đa phổ / LiDAR chuyên dụng', NULL::numeric, NULL::numeric, 2.0::numeric, NULL::varchar, NULL::varchar, NULL::int, 109)
) AS v(category, calc_type, rule_key, description, fixed_amount, percentage, multiplier, pricing_profile, media_component, included_qty, priority)
WHERE p.status = 'ACTIVE'
  AND NOT EXISTS (
      SELECT 1 FROM pricing_rules r
      WHERE r.policy_id = p.id
        AND r.enabled = true
        AND r.category = v.category
        AND upper(r.rule_key) = upper(v.rule_key)
  );
