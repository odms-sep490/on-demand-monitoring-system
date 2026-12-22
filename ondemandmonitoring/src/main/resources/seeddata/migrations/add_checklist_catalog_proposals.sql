-- M1a. Review-only versions. Never insert into the live service, price or checklist catalog.
-- Run in the object catalog transaction after add_object_services.sql.
CREATE TABLE IF NOT EXISTS checklist_definition_versions (
    code varchar(20) NOT NULL,
    revision integer NOT NULL CHECK (revision > 0),
    title_vi text NOT NULL, title_en text NOT NULL,
    acceptance_vi text NOT NULL, acceptance_en text NOT NULL,
    media_type varchar(8) NOT NULL CHECK (media_type IN ('IMAGE','VIDEO')),
    image_criterion_vi text,
    stage varchar(12) NOT NULL CHECK (stage IN ('PROPOSED','DEFERRED')),
    PRIMARY KEY (code, revision),
    CHECK (btrim(title_vi) <> '' AND btrim(title_en) <> ''
       AND btrim(acceptance_vi) <> '' AND btrim(acceptance_en) <> ''),
    CHECK ((media_type='VIDEO' AND image_criterion_vi IS NULL)
       OR (media_type='IMAGE' AND coalesce(btrim(image_criterion_vi),'') <> ''))
);

-- Keep seed codes even on installations missing legacy rows. Resolve their local IDs at read time.
CREATE TABLE IF NOT EXISTS checklist_definition_origins (
    code varchar(20) NOT NULL, revision integer NOT NULL,
    seed_code varchar(20) NOT NULL,
    decision varchar(12) NOT NULL CHECK (decision IN ('KEEP','REVISE','CONSOLIDATE')),
    PRIMARY KEY(code,revision,seed_code),
    FOREIGN KEY(code,revision) REFERENCES checklist_definition_versions(code,revision)
);

CREATE TABLE IF NOT EXISTS object_service_checklist_candidates (
    profile_id uuid NOT NULL REFERENCES object_service_profiles(id),
    code varchar(20) NOT NULL, revision integer NOT NULL,
    PRIMARY KEY(profile_id,code,revision),
    FOREIGN KEY(code,revision) REFERENCES checklist_definition_versions(code,revision)
);

-- The acceptance rule covers the complete delivery. The AI criterion covers a single photo.
WITH definitions(code,title_vi,title_en,acceptance_vi,acceptance_en) AS (VALUES
  ('GEN01', 'Chụp tổng quan đối tượng', 'Object overview', 'Thấy trọn đối tượng và mốc nhận diện xung quanh.', 'Include the whole target and a surrounding landmark.'),
  ('GEN02', 'Ghi nhận toàn cảnh khu vực', 'Site panorama', 'Nhìn rõ ranh giới khảo sát và bối cảnh liền kề.', 'Show the surveyed boundaries and adjoining area.'),
  ('GEN03', 'Ghi nhận từng phân khu', 'Zone coverage', 'Mỗi phân khu đã chọn có góc nhìn nhận diện được vị trí.', 'Identify the location of each selected zone.'),
  ('GEN04', 'Chụp vị trí được chỉ định', 'Requested locations', 'Từng vị trí bắt buộc có ảnh rõ và mốc đối chiếu.', 'Show each required location and a reference landmark.'),
  ('GEN05', 'Quan sát vị trí khó tiếp cận', 'Hard-to-reach areas', 'Thể hiện phần quan sát được và ghi rõ phần bị che khuất.', 'Show the visible area and document obstructions.'),
  ('GEN06', 'Ghi nhận chi tiết dấu hiệu bất thường', 'Visible anomalies', 'Có ảnh định vị và ảnh chi tiết khi phát hiện, hoặc ảnh đủ rõ để ghi nhận không phát hiện.', 'Show context and detail for findings or a clear view supporting no visible finding.'),
  ('GEN07', 'Ghi nhận hiện trạng lúc kết thúc', 'End-of-visit condition', 'Thể hiện đúng khu vực vào cuối đợt, phân biệt với ảnh đầu đợt.', 'Show the target at the end of the visit separately from opening views.'),
  ('GEN08', 'Quay video liên tục quanh công trình', 'Continuous perimeter video', 'Video liền mạch, đủ thời lượng, bao quát các mặt đã thống nhất.', 'Provide an uninterrupted clip covering the agreed duration and sides.'),
  ('CON01', 'Ghi nhận hiện trạng tổng thể công trình', 'Overall construction condition', 'Nhận diện được các khối công trình và hạng mục đang triển khai.', 'Identify building sections and active work areas.'),
  ('CON02', 'Theo dõi tiến độ từng hạng mục', 'Progress by work area', 'Thể hiện mốc và phần đã thi công của từng hạng mục cần đối chiếu.', 'Show reference points and completed portions for each requested work area.'),
  ('CON03', 'Ghi nhận khu vực tập kết vật liệu', 'Material storage areas', 'Nhìn rõ vị trí tập kết và phạm vi chiếm dụng quan sát được.', 'Identify storage locations and their visible footprint.'),
  ('CON04', 'Ghi nhận tuyến ra vào công trường', 'Construction access routes', 'Theo dõi được tuyến từ cổng đến các điểm giao đã chọn.', 'Trace the route from the entrance to the selected junctions.'),
  ('CON05', 'Chụp đối chiếu theo mốc thi công', 'Milestone comparison views', 'Góc chụp và mốc cố định đủ để so sánh với kỳ trước.', 'Match the reference viewpoint and fixed markers of the earlier visit.'),
  ('EXT01', 'Chụp các mặt ngoài công trình', 'Exterior elevations', 'Mỗi ảnh thấy rõ ít nhất một mặt ngoài. Cả bộ đủ các mặt đã thống nhất.', 'Each photo clearly shows at least one exterior face. The set covers all agreed faces.'),
  ('EXT02', 'Quan sát bề mặt tường ngoài', 'Exterior wall surfaces', 'Nhìn rõ kết cấu bề mặt tại vùng cần quan sát, kể cả khi không thấy nứt hoặc bong tróc.', 'Show surface detail even when no cracks or peeling are visible.'),
  ('EXT03', 'Quan sát cửa và chi tiết gắn ngoài', 'Windows and exterior fixtures', 'Nhìn rõ chi tiết được chọn và vị trí tiếp giáp với mặt ngoài.', 'Show each requested fixture and its visible junction with the facade.'),
  ('ROOF01', 'Ghi nhận bề mặt mái', 'Roof surfaces', 'Bao quát các phần mái đã chọn, thấy rõ lớp phủ và vùng đọng nước nếu có.', 'Cover the selected roof sections and show the surface and any visible pooling.'),
  ('ROOF02', 'Quan sát thiết bị và kết cấu trên mái', 'Rooftop fixtures', 'Nhận diện từng thiết bị đã chọn và điểm tiếp giáp quan sát được.', 'Identify requested rooftop equipment and visible attachment areas.'),
  ('ROOF03', 'Quan sát mép mái và mối nối', 'Roof edges and joints', 'Theo dõi được đường mép và mối nối trên đoạn đã yêu cầu.', 'Show the specified edge and joint along the requested section.'),
  ('ROOF04', 'Quan sát máng thoát nước mái', 'Roof drainage', 'Thấy rõ lòng máng và miệng thoát trong phạm vi tiếp cận được.', 'Show accessible gutter channels and drain openings.'),
  ('LAND01', 'Ghi nhận phân bố mảng xanh', 'Green space distribution', 'Phân biệt mảng cây, bãi cỏ và đường đi trong khu vực.', 'Distinguish planted areas, lawn and paths across the site.'),
  ('LAND02', 'Quan sát hiện trạng tán cây', 'Tree canopy condition', 'Nhìn rõ màu sắc và độ liền tán của các cụm cây quan tâm.', 'Show canopy colour and continuity for the selected trees.'),
  ('LAND03', 'Ghi nhận tình trạng thảm cỏ', 'Lawn condition', 'Thể hiện bề mặt cỏ và ranh giới vùng thưa hoặc đổi màu nếu có.', 'Show lawn coverage and edges of any sparse or discoloured patches.'),
  ('LAND04', 'Kiểm tra lối đi trong khuôn viên', 'Landscape paths', 'Quan sát được mặt đường và các đoạn bị che nếu có.', 'Show the path surface and document any obscured sections.'),
  ('FOR01', 'Ghi nhận toàn cảnh lô rừng', 'Forest plot overview', 'Nhận diện ranh giới lô và các mốc địa hình đặc trưng.', 'Identify plot boundaries and distinctive terrain markers.'),
  ('FOR02', 'Quan sát khoảng trống tán rừng', 'Forest canopy gaps', 'Ghi nhận tính liên tục của tán và vị trí khoảng trống nếu có.', 'Show canopy continuity and locate visible gaps if present.'),
  ('FOR03', 'Ghi nhận dấu hiệu bất thường trong rừng', 'Forest disturbance indicators', 'Bao quát vùng nghi vấn và ghi rõ dấu hiệu quan sát được hoặc không phát hiện.', 'Cover the suspected area and document visible indicators or their absence.'),
  ('FOR04', 'Ghi nhận đường ranh và lối mở', 'Forest edges and openings', 'Theo dõi được đường ranh theo các mốc đã chọn và lối mở nếu có.', 'Trace the marked forest edge and any visible openings.'),
  ('INF01', 'Ghi nhận tuyến hạ tầng', 'Infrastructure corridor', 'Bao quát đoạn tuyến từ mốc đầu đến mốc cuối.', 'Cover the corridor between the agreed endpoints.'),
  ('INF02', 'Quan sát bề mặt đường', 'Road surface', 'Nhìn rõ bề mặt đoạn đường và các vị trí cần chú ý.', 'Show road surface detail at each selected section.'),
  ('INF03', 'Quan sát trụ và điểm liên kết', 'Supports and connections', 'Thấy thân trụ và các liên kết lộ thiên theo yêu cầu.', 'Show the support body and requested exposed connections.'),
  ('INF04', 'Ghi nhận mương thoát nước', 'Drainage channels', 'Quan sát được lòng mương và các điểm giao dọc đoạn tuyến.', 'Show the channel bed and junctions along the segment.'),
  ('AGR01', 'Ghi nhận tổng thể lô canh tác', 'Crop plot overview', 'Nhận diện đường ranh lô và cách bố trí luống.', 'Identify plot boundaries and row layout.'),
  ('AGR02', 'Quan sát độ đồng đều cây trồng', 'Crop uniformity', 'Thấy rõ khác biệt màu sắc hoặc khoảng trống nếu có giữa các luống.', 'Show colour variations or visible gaps between rows if present.'),
  ('AGR03', 'Ghi nhận tuyến tưới tiêu', 'Irrigation routes', 'Thể hiện các tuyến tưới hữu hình và điểm giao đã chọn.', 'Show visible irrigation lines and requested junctions.'),
  ('WAT01', 'Ghi nhận phạm vi mặt nước', 'Water surface extent', 'Thấy đường bờ và mặt nước trong phần diện tích đã chọn.', 'Show shoreline and surface across the selected water area.'),
  ('WAT02', 'Quan sát vật nổi trên mặt nước', 'Floating objects', 'Thấy rõ bề mặt tại vùng cần quan sát và vật nổi nếu có.', 'Show surface detail and any floating objects in the target zone.'),
  ('WAT03', 'Ghi nhận hiện trạng ven bờ', 'Shoreline condition', 'Theo dõi được đường tiếp giáp giữa đất và nước theo các mốc.', 'Trace the land and water boundary between the agreed markers.')
)
INSERT INTO checklist_definition_versions
    (code,revision,title_vi,title_en,acceptance_vi,acceptance_en,media_type,image_criterion_vi,stage)
SELECT code,1,title_vi,title_en,acceptance_vi,acceptance_en,
    CASE WHEN code='GEN08' THEN 'VIDEO' ELSE 'IMAGE' END,
    CASE code
      WHEN 'GEN08' THEN NULL
      WHEN 'EXT01' THEN 'Ảnh thấy rõ đường nét hoặc chi tiết bề mặt trên ít nhất một mặt ngoài công trình.'
      WHEN 'GEN04' THEN 'Ảnh nhìn rõ vị trí được yêu cầu và mốc nhận diện liên quan.'
      WHEN 'GEN06' THEN 'Ảnh đủ rõ để quan sát vùng cần kiểm tra. Không yêu cầu có hư hỏng.'
      WHEN 'CON05' THEN 'Ảnh thấy rõ hạng mục và mốc cố định dùng để đối chiếu.'
      ELSE acceptance_vi END,
    CASE WHEN left(code,3) IN ('INF','AGR','WAT') THEN 'DEFERRED' ELSE 'PROPOSED' END
FROM definitions ON CONFLICT (code,revision) DO NOTHING;

INSERT INTO checklist_definition_origins(code,revision,seed_code,decision) VALUES
  ('GEN01',1,'S4005','KEEP'),
  ('GEN02',1,'S4011','KEEP'),
  ('GEN02',1,'S4014','CONSOLIDATE'),
  ('GEN03',1,'S4012','KEEP'),
  ('GEN04',1,'S4013','CONSOLIDATE'),
  ('GEN04',1,'S4018','CONSOLIDATE'),
  ('GEN05',1,'S4004','REVISE'),
  ('GEN06',1,'S4010','REVISE'),
  ('GEN07',1,'S4006','CONSOLIDATE'),
  ('GEN07',1,'S4019','CONSOLIDATE'),
  ('GEN08',1,'S4021','REVISE'),
  ('CON01',1,'S4001','REVISE'),
  ('CON01',1,'S4007','CONSOLIDATE'),
  ('CON02',1,'S4002','KEEP'),
  ('EXT01',1,'S4020','REVISE'),
  ('EXT02',1,'S4003','REVISE'),
  ('ROOF01',1,'S4008','REVISE'),
  ('ROOF02',1,'S4009','REVISE'),
  ('LAND02',1,'S4016','REVISE'),
  ('FOR01',1,'S4015','KEEP'),
  ('FOR03',1,'S4017','REVISE')
ON CONFLICT (code,revision,seed_code) DO NOTHING;

WITH assignments(code,profiles) AS (VALUES
  ('GEN01',ARRAY[1,2,3,4,5,6,7,8,9]),
  ('GEN02',ARRAY[1,2,6,7,8,9]),
  ('GEN03',ARRAY[1,2,6,7]),
  ('GEN04',ARRAY[1,2,3,4,5,6,7,8,9]),
  ('GEN05',ARRAY[1,3,4,5]),
  ('GEN06',ARRAY[1,2,3,4,5,6,7,8,9]),
  ('GEN07',ARRAY[1,2,3,4,6,7]),
  ('GEN08',ARRAY[1,2,3]),
  ('CON01',ARRAY[2]),
  ('CON02',ARRAY[2]),
  ('CON03',ARRAY[2]),
  ('CON04',ARRAY[2]),
  ('CON05',ARRAY[2]),
  ('EXT01',ARRAY[3]),
  ('EXT02',ARRAY[3]),
  ('EXT03',ARRAY[3]),
  ('ROOF01',ARRAY[4]),
  ('ROOF02',ARRAY[4]),
  ('ROOF03',ARRAY[4]),
  ('ROOF04',ARRAY[4]),
  ('LAND01',ARRAY[6]),
  ('LAND02',ARRAY[6]),
  ('LAND03',ARRAY[6]),
  ('LAND04',ARRAY[6]),
  ('FOR01',ARRAY[7]),
  ('FOR02',ARRAY[7]),
  ('FOR03',ARRAY[7]),
  ('FOR04',ARRAY[7]),
  ('INF01',ARRAY[5]),
  ('INF02',ARRAY[5]),
  ('INF03',ARRAY[5]),
  ('INF04',ARRAY[5]),
  ('AGR01',ARRAY[8]),
  ('AGR02',ARRAY[8]),
  ('AGR03',ARRAY[8]),
  ('WAT01',ARRAY[9]),
  ('WAT02',ARRAY[9]),
  ('WAT03',ARRAY[9])
), services(n,profile_code) AS (VALUES
  (1,'AREA_MONITORING'), (2,'CONSTRUCTION_PROGRESS'), (3,'EXTERIOR_INSPECTION'),
  (4,'ROOF_INSPECTION'), (5,'INFRASTRUCTURE_INSPECTION'), (6,'LANDSCAPE_MONITORING'),
  (7,'FOREST_MONITORING'), (8,'CROP_MONITORING'), (9,'WATER_MONITORING')
)
INSERT INTO object_service_checklist_candidates(profile_id,code,revision)
SELECT p.id,a.code,1 FROM assignments a JOIN services s ON s.n=ANY(a.profiles)
JOIN object_service_profiles p ON p.code=s.profile_code
ON CONFLICT (profile_id,code,revision) DO NOTHING;
