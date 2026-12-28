-- M01. Run inside the P2 catalog transaction after the base service schema.
-- Profile UUIDs belong to the new wizard only. Never write legacy prices or links.
CREATE TABLE IF NOT EXISTS object_service_profiles (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code varchar(80) NOT NULL UNIQUE,
    catalog_service_id varchar(255) UNIQUE REFERENCES services(id) ON DELETE SET NULL,
    name_vi varchar(150) NOT NULL, name_en varchar(150) NOT NULL,
    description_vi varchar(1000) NOT NULL, description_en varchar(1000) NOT NULL,
    pilot boolean NOT NULL DEFAULT false, active boolean NOT NULL DEFAULT false,
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    CHECK (NOT active OR (
        btrim(name_vi) <> '' AND btrim(name_en) <> '' AND
        btrim(description_vi) <> '' AND btrim(description_en) <> ''))
);
CREATE TABLE IF NOT EXISTS monitoring_object_type_services (
    object_type_code varchar(48) REFERENCES monitoring_object_types(code) ON DELETE CASCADE,
    service_id uuid REFERENCES object_service_profiles(id),
    compatibility varchar(20) NOT NULL CHECK (compatibility IN
        ('RECOMMENDED','AVAILABLE','REVIEW_REQUIRED','NOT_SUPPORTED')),
    display_order int NOT NULL CHECK (display_order BETWEEN 0 AND 9999),
    guidance_vi varchar(1000) NOT NULL DEFAULT '', guidance_en varchar(1000) NOT NULL DEFAULT '',
    reason_vi varchar(500) NOT NULL DEFAULT '', reason_en varchar(500) NOT NULL DEFAULT '',
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    PRIMARY KEY (object_type_code,service_id),
    CHECK (compatibility <> 'NOT_SUPPORTED' OR (btrim(reason_vi) <> '' AND btrim(reason_en) <> ''))
);
CREATE INDEX IF NOT EXISTS ix_type_services_reverse ON monitoring_object_type_services(service_id);
CREATE TABLE IF NOT EXISTS service_combination_rules (
    a uuid REFERENCES object_service_profiles(id), b uuid REFERENCES object_service_profiles(id),
    PRIMARY KEY (a,b), CHECK (a < b),
    action varchar(20) NOT NULL CHECK (action IN ('WARNING','REQUIRE_REASON','BLOCK')),
    message_vi varchar(500) NOT NULL CHECK (btrim(message_vi) <> ''),
    message_en varchar(500) NOT NULL CHECK (btrim(message_en) <> ''),
    active boolean NOT NULL DEFAULT true,
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0)
);
CREATE TABLE IF NOT EXISTS order_service_settings (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    version bigint NOT NULL CHECK (version >= 0),
    default_service_id uuid REFERENCES object_service_profiles(id),
    per_object int NOT NULL DEFAULT 5 CHECK (per_object BETWEEN 1 AND 10),
    per_order int NOT NULL DEFAULT 50 CHECK (per_order BETWEEN 20 AND 100),
    custom_per_object int NOT NULL DEFAULT 3 CHECK (custom_per_object BETWEEN 1 AND 5 AND custom_per_object <= per_object),
    custom_per_order int NOT NULL DEFAULT 10 CHECK (custom_per_order BETWEEN 1 AND 20),
    warning_percent int NOT NULL DEFAULT 80 CHECK (warning_percent BETWEEN 50 AND 95),
    allow_custom boolean NOT NULL DEFAULT true, allow_bulk boolean NOT NULL DEFAULT true,
    checklist_advice boolean NOT NULL DEFAULT true, output_advice boolean NOT NULL DEFAULT true,
    allow_photos boolean NOT NULL DEFAULT true
);
-- P2 history uses an independent version sequence and snapshot shape.
CREATE TABLE IF NOT EXISTS order_service_config_history (
    version bigint PRIMARY KEY CHECK (version > 0), actor_id varchar(128) NOT NULL,
    changed_at timestamptz NOT NULL DEFAULT now(), diff jsonb NOT NULL
);
INSERT INTO order_service_settings(version) VALUES (0) ON CONFLICT (singleton) DO NOTHING;

WITH seed(n, code, legacy, vi, en, brief_vi, brief_en) AS (VALUES
 (1,'AREA_MONITORING','AREA_MONITORING','Giám sát khu vực','Site survey','Quan sát tổng thể, ghi nhận hiện trạng và các vị trí cần theo dõi trong khu vực.','Document the site and points of interest.'),
 (2,'CONSTRUCTION_PROGRESS','CONSTRUCTION_MONITORING','Giám sát công trình','Construction monitoring','Ghi nhận hiện trạng và tiến độ thi công bằng hình ảnh, video từ drone.','Document work in progress.'),
 (3,'EXTERIOR_INSPECTION','FACTORY_INSPECTION','Kiểm tra nhà xưởng','Factory inspection','Kiểm tra mái, kết cấu bên ngoài và các vị trí khó tiếp cận bằng drone.','Inspect external surfaces for visible anomalies.'),
 (4,'ROOF_INSPECTION',NULL,'Kiểm tra mái công trình','Roof inspection','Quan sát bề mặt và các chi tiết mái.','Inspect roof surfaces and details.'),
 (5,'INFRASTRUCTURE_INSPECTION',NULL,'Kiểm tra hiện trạng cơ sở hạ tầng','Infrastructure inspection','Ghi nhận tình trạng hạ tầng.','Document infrastructure condition.'),
 (6,'LANDSCAPE_MONITORING',NULL,'Giám sát cây xanh và cảnh quan','Landscape monitoring','Quan sát cây xanh và cảnh quan khuôn viên.','Observe greenery and landscaping.'),
 (7,'FOREST_MONITORING','FOREST_MONITORING','Giám sát rừng','Forest monitoring','Quan sát hiện trạng rừng, theo dõi thảm thực vật và ghi nhận khu vực bất thường.','Document forest cover and condition.'),
 (8,'CROP_MONITORING',NULL,'Giám sát hiện trạng cây trồng','Crop monitoring','Quan sát tình trạng cây trồng.','Observe crop condition.'),
 (9,'WATER_MONITORING',NULL,'Giám sát hiện trạng mặt nước','Water monitoring','Quan sát bề mặt vùng nước.','Observe surface water conditions.')
)
INSERT INTO object_service_profiles(id,code,catalog_service_id,name_vi,name_en,description_vi,description_en,pilot,active)
SELECT ('00000000-0000-4000-8000-00000000000'||n)::uuid,seed.code,s.id,vi,en,brief_vi,brief_en,n IN (1,2,3,7),n IN (1,2,3,7) AND s.id IS NOT NULL
FROM seed LEFT JOIN services s ON s.code=seed.legacy
WHERE (SELECT version FROM order_service_settings)=0;

-- Bind all active monitoring services uniformly as AVAILABLE across all object types.
INSERT INTO monitoring_object_type_services(object_type_code,service_id,compatibility,display_order)
SELECT t.code, ('00000000-0000-4000-8000-00000000000'||col.n)::uuid, 'AVAILABLE', col.pos
FROM monitoring_object_types t
CROSS JOIN unnest(ARRAY[1,2,3,7]) WITH ORDINALITY AS col(n,pos)
WHERE (SELECT version FROM order_service_settings)=0;

UPDATE order_service_settings SET version=1 WHERE version=0;
