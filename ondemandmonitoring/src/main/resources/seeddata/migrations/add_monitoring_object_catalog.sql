-- Run as one transaction. Version zero exists only during first-time initialization.
CREATE TABLE IF NOT EXISTS monitoring_object_settings (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    version bigint NOT NULL CHECK (version >= 0),
    settings jsonb NOT NULL CHECK (jsonb_typeof(settings) = 'object')
);
CREATE TABLE IF NOT EXISTS monitoring_object_types (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code varchar(48) UNIQUE NOT NULL CHECK (code ~ '^[A-Z][A-Z0-9_]{1,47}$'),
    name_vi varchar(150) NOT NULL,
    name_en varchar(150) NOT NULL,
    description_vi varchar(1000) NOT NULL DEFAULT '',
    description_en varchar(1000) NOT NULL DEFAULT '',
    icon varchar(32) NOT NULL,
    color varchar(7) NOT NULL CHECK (color ~ '^#[0-9a-fA-F]{6}$'),
    display_order integer NOT NULL CHECK (display_order BETWEEN 0 AND 9999),
    active boolean NOT NULL,
    allow_manual boolean NOT NULL,
    min_area_m2 numeric NOT NULL CHECK (min_area_m2 >= 0),
    warn_area_m2 numeric NOT NULL CHECK (warn_area_m2 >= 0),
    CHECK (code NOT IN ('WHOLE_AREA','OTHER') OR
        (active AND allow_manual = (code = 'OTHER') AND min_area_m2 = 0))
);
CREATE TABLE IF NOT EXISTS monitoring_object_field_definitions (
    code varchar(48) PRIMARY KEY CHECK (code ~ '^[A-Z][A-Z0-9_]{1,47}$'),
    name_vi varchar(150) NOT NULL, name_en varchar(150) NOT NULL,
    hint_vi varchar(500) NOT NULL DEFAULT '', hint_en varchar(500) NOT NULL DEFAULT '',
    kind varchar(16) NOT NULL CHECK (kind IN ('TEXT','LONG_TEXT','INTEGER','DECIMAL','SINGLE','MULTIPLE','BOOLEAN','DATE')),
    unit varchar(20) NOT NULL DEFAULT '',
    minimum numeric, maximum numeric,
    options jsonb NOT NULL DEFAULT '[]' CHECK (jsonb_typeof(options) = 'array'),
    active boolean NOT NULL DEFAULT true,
    CHECK (minimum <= maximum)
);
CREATE TABLE IF NOT EXISTS monitoring_object_type_fields (
    type_code varchar(48) REFERENCES monitoring_object_types(code),
    field_code varchar(48) REFERENCES monitoring_object_field_definitions(code),
    required boolean NOT NULL,
    position integer NOT NULL CHECK (position >= 0),
    PRIMARY KEY (type_code,field_code), UNIQUE(type_code,position)
);
CREATE INDEX IF NOT EXISTS ix_monitoring_field_usage ON monitoring_object_type_fields(field_code);
CREATE TABLE IF NOT EXISTS monitoring_object_osm_rules (
    rule_code varchar(48) PRIMARY KEY,
    type_code varchar(48) NOT NULL REFERENCES monitoring_object_types(code)
        CHECK (type_code NOT IN ('WHOLE_AREA','OTHER')),
    priority integer NOT NULL CHECK (priority BETWEEN 0 AND 9999),
    active boolean NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_monitoring_rule_type ON monitoring_object_osm_rules(type_code);
CREATE TABLE IF NOT EXISTS monitoring_object_relation_rules (
    parent_code varchar(48) REFERENCES monitoring_object_types(code) CHECK (parent_code <> 'WHOLE_AREA'),
    child_code varchar(48) REFERENCES monitoring_object_types(code) CHECK (child_code <> 'WHOLE_AREA'),
    decision varchar(10) NOT NULL CHECK (decision IN ('ALLOW','CONFIRM','DENY')),
    PRIMARY KEY (parent_code,child_code)
);
CREATE TABLE IF NOT EXISTS monitoring_object_config_history (
    version bigint PRIMARY KEY, actor_id varchar(128) NOT NULL,
    changed_at timestamptz NOT NULL DEFAULT now(),
    operation varchar(128) NOT NULL, snapshot jsonb NOT NULL
);

INSERT INTO monitoring_object_settings(version,settings)
VALUES (0,'{"osmEnabled":true,"partial":50,"almost":90,"coverage":80,"notice":10,"confirm":50,"duplicate":90,"objectLimit":10,"warnAt":8,"manualMin":1,"photosPerObject":5,"photosPerOrder":30,"photoMb":10,"totalMb":100,"fieldsPerType":20}')
ON CONFLICT (singleton) DO NOTHING;

INSERT INTO monitoring_object_types (code,name_vi,name_en,icon,color,display_order,active,allow_manual,min_area_m2,warn_area_m2)
SELECT * FROM (VALUES
    ('BUILDING', 'Nhà và công trình', 'Buildings', '🏢', '#2563eb', 10, true, true, 20, 5),
    ('CONSTRUCTION', 'Công trình đang xây dựng', 'Construction', '🏗️', '#ea580c', 20, true, true, 25, 5),
    ('INDUSTRIAL', 'Nhà xưởng và khu công nghiệp', 'Industrial sites', '🏭', '#475569', 30, true, true, 30, 5),
    ('SPORTS', 'Sân thể thao', 'Sports grounds', '⚽', '#15803d', 40, true, true, 50, 10),
    ('PARKING', 'Bãi đỗ xe', 'Parking', '🅿️', '#0369a1', 50, true, true, 20, 5),
    ('GREEN_SPACE', 'Sân vườn và không gian xanh', 'Green spaces', '🌳', '#16a34a', 60, true, true, 15, 2),
    ('FOREST', 'Rừng', 'Forest', '🌲', '#166534', 70, true, true, 100, 10),
    ('AGRICULTURE', 'Đất nông nghiệp', 'Farmland', '🌾', '#a16207', 80, true, true, 100, 10),
    ('WATER', 'Mặt nước', 'Water bodies', '🌊', '#0284c7', 90, true, true, 15, 2),
    ('LAND', 'Khu đất', 'Land', '🟫', '#92400e', 100, true, true, 25, 5),
    ('INFRASTRUCTURE', 'Cơ sở hạ tầng', 'Infrastructure', '🛣️', '#64748b', 110, true, true, 20, 2),
    ('WHOLE_AREA', 'Toàn khu vực', 'Entire area', '🗺️', '#4f46e5', 120, true, false, 0, 0),
    ('OTHER', 'Đối tượng khác', 'Other', '📍', '#9333ea', 130, true, true, 0, 1)
) AS seed WHERE (SELECT version FROM monitoring_object_settings) = 0;

INSERT INTO monitoring_object_field_definitions (code,name_vi,name_en,kind,unit,minimum,options)
SELECT * FROM (VALUES
    ('FACILITY', 'Loại công trình', 'Building type', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Nhà ở","nameEn":"House"},{"code":"V2","nameVi":"Chung cư","nameEn":"Apartment building"},{"code":"V3","nameVi":"Trường học","nameEn":"School"},{"code":"V4","nameVi":"Bệnh viện","nameEn":"Hospital"},{"code":"V5","nameVi":"Văn phòng","nameEn":"Office"},{"code":"V6","nameVi":"Trung tâm thương mại","nameEn":"Shopping centre"},{"code":"V7","nameVi":"Công trình công cộng","nameEn":"Public building"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('FLOORS', 'Số tầng hiện tại', 'Current floors', 'INTEGER', '', 0, '[]'::jsonb),
    ('HEIGHT', 'Chiều cao ước tính', 'Estimated height', 'DECIMAL', 'm', 0, '[]'::jsonb),
    ('ACTIVITY', 'Tình trạng sử dụng', 'Operating status', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Đang hoạt động","nameEn":"In use"},{"code":"V2","nameVi":"Ngừng hoạt động","nameEn":"Inactive"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('ROOF', 'Đặc điểm mái', 'Roof shape', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Mái bằng","nameEn":"Flat"},{"code":"V2","nameVi":"Mái dốc","nameEn":"Pitched"},{"code":"V3","nameVi":"Mái vòm","nameEn":"Domed"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('NOTES', 'Đặc điểm đặc biệt', 'Special features', 'LONG_TEXT', '', null, '[]'::jsonb),
    ('STAGE', 'Giai đoạn thi công', 'Construction stage', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Chuẩn bị mặt bằng","nameEn":"Site preparation"},{"code":"V2","nameVi":"Thi công móng","nameEn":"Foundation"},{"code":"V3","nameVi":"Thi công phần thân","nameEn":"Structure"},{"code":"V4","nameVi":"Thi công mái","nameEn":"Roofing"},{"code":"V5","nameVi":"Hoàn thiện","nameEn":"Finishing"},{"code":"V6","nameVi":"Tạm dừng","nameEn":"Paused"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('PLANNED_FLOORS', 'Số tầng dự kiến', 'Planned floors', 'INTEGER', '', 0, '[]'::jsonb),
    ('HIGH_EQUIPMENT', 'Thiết bị trên cao', 'Elevated equipment', 'BOOLEAN', '', null, '[]'::jsonb),
    ('INDUSTRY', 'Loại cơ sở', 'Facility type', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Nhà xưởng","nameEn":"Factory"},{"code":"V2","nameVi":"Kho","nameEn":"Warehouse"},{"code":"V3","nameVi":"Khu công nghiệp","nameEn":"Industrial park"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('RESTRICTED', 'Hạn chế tiếp cận', 'Restricted access', 'BOOLEAN', '', null, '[]'::jsonb),
    ('SPORT', 'Loại sân', 'Sport', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Bóng đá","nameEn":"Football"},{"code":"V2","nameVi":"Quần vợt","nameEn":"Tennis"},{"code":"V3","nameVi":"Bóng rổ","nameEn":"Basketball"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('SURFACE', 'Loại bề mặt', 'Surface', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Cỏ tự nhiên","nameEn":"Grass"},{"code":"V2","nameVi":"Cỏ nhân tạo","nameEn":"Artificial turf"},{"code":"V3","nameVi":"Bê tông","nameEn":"Concrete"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('SPACE', 'Không gian', 'Setting', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Ngoài trời","nameEn":"Outdoor"},{"code":"V2","nameVi":"Trong nhà","nameEn":"Indoor"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('STANDS', 'Có khán đài', 'Spectator stands', 'BOOLEAN', '', null, '[]'::jsonb),
    ('NETS', 'Có lưới hoặc cột đèn cao', 'High nets or floodlights', 'BOOLEAN', '', null, '[]'::jsonb),
    ('VEHICLE', 'Loại phương tiện', 'Vehicles', 'MULTIPLE', '', null, '[{"code":"V1","nameVi":"Xe máy","nameEn":"Motorcycles"},{"code":"V2","nameVi":"Ô tô","nameEn":"Cars"},{"code":"V3","nameVi":"Xe tải","nameEn":"Trucks"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('PARKING_TYPE', 'Hình thức bãi đỗ', 'Parking type', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Ngoài trời","nameEn":"Outdoor"},{"code":"V2","nameVi":"Trong nhà","nameEn":"Indoor"},{"code":"V3","nameVi":"Nhiều tầng","nameEn":"Multi-storey"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('COVERED', 'Có mái che', 'Covered', 'BOOLEAN', '', null, '[]'::jsonb),
    ('GREEN_TYPE', 'Loại không gian', 'Green space type', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Sân vườn","nameEn":"Garden"},{"code":"V2","nameVi":"Công viên","nameEn":"Park"},{"code":"V3","nameVi":"Thảm cỏ","nameEn":"Lawn"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('VEGETATION', 'Thực vật chủ yếu', 'Vegetation', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Cây cảnh","nameEn":"Ornamental plants"},{"code":"V2","nameVi":"Cây gỗ","nameEn":"Trees"},{"code":"V3","nameVi":"Cỏ","nameEn":"Grass"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('TREE_HEIGHT', 'Chiều cao cây ước tính', 'Estimated plant height', 'DECIMAL', 'm', 0, '[]'::jsonb),
    ('DENSITY', 'Mật độ cây', 'Plant density', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Thưa","nameEn":"Sparse"},{"code":"V2","nameVi":"Trung bình","nameEn":"Moderate"},{"code":"V3","nameVi":"Dày","nameEn":"Dense"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('STRUCTURES', 'Có công trình xen kẽ', 'Structures present', 'BOOLEAN', '', null, '[]'::jsonb),
    ('FOREST_TYPE', 'Loại rừng', 'Forest type', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Rừng trồng","nameEn":"Plantation"},{"code":"V2","nameVi":"Rừng tự nhiên","nameEn":"Natural forest"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('TREE', 'Loại cây chủ yếu', 'Main tree species', 'TEXT', '', null, '[]'::jsonb),
    ('TERRAIN', 'Địa hình', 'Terrain', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Bằng phẳng","nameEn":"Flat"},{"code":"V2","nameVi":"Đồi dốc","nameEn":"Hilly"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('FARMING', 'Hình thức canh tác', 'Farming type', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Vườn cây","nameEn":"Orchard"},{"code":"V2","nameVi":"Ruộng","nameEn":"Field"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('CROP', 'Loại cây trồng', 'Crop', 'TEXT', '', null, '[]'::jsonb),
    ('GROWTH', 'Giai đoạn sinh trưởng', 'Growth stage', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Cây non","nameEn":"Seedling"},{"code":"V2","nameVi":"Ra hoa","nameEn":"Flowering"},{"code":"V3","nameVi":"Thu hoạch","nameEn":"Harvest"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('GREENHOUSE', 'Có nhà kính hoặc lưới che', 'Greenhouse or netting', 'BOOLEAN', '', null, '[]'::jsonb),
    ('WATER_TYPE', 'Loại mặt nước', 'Water body', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Sông","nameEn":"River"},{"code":"V2","nameVi":"Hồ","nameEn":"Lake"},{"code":"V3","nameVi":"Ao","nameEn":"Pond"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('WATER_USE', 'Mục đích sử dụng', 'Water use', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Thủy sản","nameEn":"Aquaculture"},{"code":"V2","nameVi":"Tưới tiêu","nameEn":"Irrigation"},{"code":"V3","nameVi":"Cảnh quan","nameEn":"Landscape"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('FLOW', 'Tình trạng mặt nước', 'Water movement', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Tĩnh","nameEn":"Still"},{"code":"V2","nameVi":"Chảy","nameEn":"Flowing"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('WATER_STRUCTURES', 'Có công trình trên mặt nước', 'Structures on water', 'BOOLEAN', '', null, '[]'::jsonb),
    ('BOATS', 'Có phương tiện thủy thường xuyên', 'Frequent vessels', 'BOOLEAN', '', null, '[]'::jsonb),
    ('LAND_TYPE', 'Loại đất theo hiện trạng', 'Land type', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Đất trống","nameEn":"Vacant land"},{"code":"V2","nameVi":"Đất đã xây dựng","nameEn":"Developed land"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('LAND_USE', 'Hiện trạng sử dụng', 'Land use', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Chưa sử dụng","nameEn":"Unused"},{"code":"V2","nameVi":"Đang sử dụng","nameEn":"In use"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('OBSTACLES', 'Có vật cản trên mặt đất', 'Ground obstacles', 'BOOLEAN', '', null, '[]'::jsonb),
    ('INFRA_TYPE', 'Loại hạ tầng', 'Infrastructure type', 'SINGLE', '', null, '[{"code":"V1","nameVi":"Cầu","nameEn":"Bridge"},{"code":"V2","nameVi":"Đường","nameEn":"Road"},{"code":"V3","nameVi":"Đập","nameEn":"Dam"},{"code":"OTHER","nameVi":"Khác","nameEn":"Other"}]'::jsonb),
    ('LENGTH', 'Chiều dài ước tính', 'Estimated length', 'DECIMAL', 'm', 0, '[]'::jsonb),
    ('TRAFFIC', 'Có phương tiện lưu thông', 'Traffic present', 'BOOLEAN', '', null, '[]'::jsonb)
) AS seed WHERE (SELECT version FROM monitoring_object_settings) = 0;

INSERT INTO monitoring_object_type_fields (type_code,field_code,required,position)
SELECT * FROM (VALUES
    ('BUILDING', 'FACILITY', false, 0),
    ('BUILDING', 'FLOORS', false, 1),
    ('BUILDING', 'HEIGHT', true, 2),
    ('BUILDING', 'ACTIVITY', false, 3),
    ('BUILDING', 'ROOF', false, 4),
    ('BUILDING', 'NOTES', false, 5),
    ('CONSTRUCTION', 'FACILITY', false, 0),
    ('CONSTRUCTION', 'STAGE', false, 1),
    ('CONSTRUCTION', 'FLOORS', false, 2),
    ('CONSTRUCTION', 'PLANNED_FLOORS', false, 3),
    ('CONSTRUCTION', 'HEIGHT', true, 4),
    ('CONSTRUCTION', 'HIGH_EQUIPMENT', false, 5),
    ('INDUSTRIAL', 'INDUSTRY', false, 0),
    ('INDUSTRIAL', 'ACTIVITY', false, 1),
    ('INDUSTRIAL', 'HEIGHT', true, 2),
    ('INDUSTRIAL', 'HIGH_EQUIPMENT', false, 3),
    ('INDUSTRIAL', 'RESTRICTED', false, 4),
    ('SPORTS', 'SPORT', false, 0),
    ('SPORTS', 'SURFACE', false, 1),
    ('SPORTS', 'SPACE', false, 2),
    ('SPORTS', 'STANDS', false, 3),
    ('SPORTS', 'NETS', false, 4),
    ('PARKING', 'VEHICLE', false, 0),
    ('PARKING', 'PARKING_TYPE', false, 1),
    ('PARKING', 'COVERED', false, 2),
    ('PARKING', 'ACTIVITY', false, 3),
    ('GREEN_SPACE', 'GREEN_TYPE', false, 0),
    ('GREEN_SPACE', 'VEGETATION', false, 1),
    ('GREEN_SPACE', 'TREE_HEIGHT', true, 2),
    ('GREEN_SPACE', 'DENSITY', false, 3),
    ('GREEN_SPACE', 'STRUCTURES', false, 4),
    ('FOREST', 'FOREST_TYPE', false, 0),
    ('FOREST', 'TREE', false, 1),
    ('FOREST', 'TREE_HEIGHT', true, 2),
    ('FOREST', 'DENSITY', false, 3),
    ('FOREST', 'TERRAIN', false, 4),
    ('AGRICULTURE', 'FARMING', false, 0),
    ('AGRICULTURE', 'CROP', false, 1),
    ('AGRICULTURE', 'GROWTH', false, 2),
    ('AGRICULTURE', 'TREE_HEIGHT', true, 3),
    ('AGRICULTURE', 'GREENHOUSE', false, 4),
    ('WATER', 'WATER_TYPE', false, 0),
    ('WATER', 'WATER_USE', false, 1),
    ('WATER', 'FLOW', false, 2),
    ('WATER', 'WATER_STRUCTURES', false, 3),
    ('WATER', 'BOATS', false, 4),
    ('LAND', 'LAND_TYPE', false, 0),
    ('LAND', 'LAND_USE', false, 1),
    ('LAND', 'TERRAIN', false, 2),
    ('LAND', 'OBSTACLES', false, 3),
    ('INFRASTRUCTURE', 'INFRA_TYPE', false, 0),
    ('INFRASTRUCTURE', 'ACTIVITY', false, 1),
    ('INFRASTRUCTURE', 'HEIGHT', true, 2),
    ('INFRASTRUCTURE', 'LENGTH', false, 3),
    ('INFRASTRUCTURE', 'TRAFFIC', false, 4),
    ('WHOLE_AREA', 'TERRAIN', false, 0),
    ('WHOLE_AREA', 'HEIGHT', true, 1),
    ('OTHER', 'HEIGHT', true, 0),
    ('OTHER', 'NOTES', false, 1)
) AS seed WHERE (SELECT version FROM monitoring_object_settings) = 0;

UPDATE monitoring_object_field_definitions
SET minimum = COALESCE(minimum, 0),
    maximum = 120
WHERE code IN ('HEIGHT', 'TREE_HEIGHT') AND maximum IS NULL AND (SELECT version FROM monitoring_object_settings) = 0;

INSERT INTO monitoring_object_osm_rules (rule_code,type_code,priority,active)
SELECT * FROM (VALUES
    ('BUILDING', 'BUILDING', 200, true),
    ('CONSTRUCTION', 'CONSTRUCTION', 20, true),
    ('INDUSTRIAL', 'INDUSTRIAL', 30, true),
    ('SPORTS', 'SPORTS', 40, true),
    ('PARKING', 'PARKING', 50, true),
    ('GREEN_SPACE', 'GREEN_SPACE', 60, true),
    ('FOREST', 'FOREST', 70, true),
    ('AGRICULTURE', 'AGRICULTURE', 80, true),
    ('WATER', 'WATER', 90, true),
    ('LAND', 'LAND', 100, true),
    ('INFRASTRUCTURE', 'INFRASTRUCTURE', 110, true)
) AS seed WHERE (SELECT version FROM monitoring_object_settings) = 0;

UPDATE monitoring_object_settings SET version = 1 WHERE version = 0;
