# P4-02 · Đối chiếu danh mục checklist

Đây là ảnh chụp danh mục r1 trên bản sao nâng cấp. Màn hình Admin đọc trực tiếp cấu hình tại thời điểm mở. Chưa phát hành cho Customer. Giữ nguyên giá, liên kết dịch vụ, tiêu chí AI hiện hành và Order cũ.

## Nguồn và mã thay thế

KEEP giữ mục tiêu, REVISE sửa phạm vi, CONSOLIDATE gộp nguồn. 21 nguồn ánh xạ đến 17 mã. 21 mã còn lại là bổ sung. S4001, S4002, S4003 và S4005 vẫn truy vết theo seed_code dù thiếu liên kết dịch vụ cũ. Nếu thiếu định nghĩa trên một DB, Admin thấy mã nguồn thiếu và hệ thống không tự khôi phục vào danh mục đang dùng.

| Mã cũ | Nội dung cũ | Đề xuất | Xử lý |
|---|---|---|---|
| S4001 | Kiểm tra tình trạng tổng thể công trình | CON01 | REVISE |
| S4002 | Ghi nhận tiến độ các khu vực đang thi công | CON02 | KEEP |
| S4003 | Kiểm tra mặt ngoài công trình | EXT02 | REVISE |
| S4004 | Quan sát khu vực khó tiếp cận | GEN05 | REVISE |
| S4005 | Chụp ảnh tổng quan công trình | GEN01 | KEEP |
| S4006 | Ghi nhận hiện trạng sau khi hoàn tất kiểm tra | GEN07 | CONSOLIDATE |
| S4007 | Kiểm tra tình trạng tổng thể nhà xưởng | CON01 | CONSOLIDATE |
| S4008 | Kiểm tra mái nhà xưởng | ROOF01 | REVISE |
| S4009 | Kiểm tra bề mặt và kết cấu phía trên | ROOF02 | REVISE |
| S4010 | Chụp ảnh các vị trí bất thường | GEN06 | REVISE |
| S4011 | Ghi nhận toàn cảnh khu vực | GEN02 | KEEP |
| S4012 | Ghi nhận các khu vực chính | GEN03 | KEEP |
| S4013 | Chụp ảnh các vị trí khách hàng yêu cầu | GEN04 | CONSOLIDATE |
| S4014 | Ghi nhận hiện trạng khu vực | GEN02 | CONSOLIDATE |
| S4015 | Ghi nhận toàn cảnh khu vực rừng | FOR01 | KEEP |
| S4016 | Quan sát tình trạng khu vực cây xanh | LAND02 | REVISE |
| S4017 | Quan sát khu vực có dấu hiệu bất thường | FOR03 | REVISE |
| S4018 | Chụp ảnh các vị trí được chỉ định | GEN04 | CONSOLIDATE |
| S4019 | Ghi nhận hiện trạng sau khi hoàn tất giám sát | GEN07 | CONSOLIDATE |
| S4020 | Chụp ảnh các mặt ngoài công trình | EXT01 | REVISE |
| S4021 | Quay video quanh công trình | GEN08 | REVISE |

## Công việc theo hồ sơ

80 liên kết dự kiến. Chỉ 2 trong 6 hồ sơ thí điểm đã có liên kết danh mục trên bản sao. Cả 9 hồ sơ đều đang tắt. Không dùng dữ liệu fixture để kích hoạt.

| Mã | Hồ sơ | Lộ trình | Mã công việc |
|---|---|---|---|
| SV01 | AREA_MONITORING | Thí điểm | GEN01, GEN02, GEN03, GEN04, GEN05, GEN06, GEN07, GEN08 |
| SV02 | CONSTRUCTION_PROGRESS | Thí điểm | CON01, CON02, CON03, CON04, CON05, GEN01, GEN02, GEN03, GEN04, GEN06, GEN07, GEN08 |
| SV03 | EXTERIOR_INSPECTION | Thí điểm | EXT01, EXT02, EXT03, GEN01, GEN04, GEN05, GEN06, GEN07, GEN08 |
| SV04 | ROOF_INSPECTION | Thí điểm | GEN01, GEN04, GEN05, GEN06, GEN07, ROOF01, ROOF02, ROOF03, ROOF04 |
| SV05 | INFRASTRUCTURE_INSPECTION | Hoãn | GEN01, GEN04, GEN05, GEN06, INF01, INF02, INF03, INF04 |
| SV06 | LANDSCAPE_MONITORING | Thí điểm | GEN01, GEN02, GEN03, GEN04, GEN06, GEN07, LAND01, LAND02, LAND03, LAND04 |
| SV07 | FOREST_MONITORING | Thí điểm | FOR01, FOR02, FOR03, FOR04, GEN01, GEN02, GEN03, GEN04, GEN06, GEN07 |
| SV08 | CROP_MONITORING | Hoãn | AGR01, AGR02, AGR03, GEN01, GEN02, GEN04, GEN06 |
| SV09 | WATER_MONITORING | Hoãn | GEN01, GEN02, GEN04, GEN06, WAT01, WAT02, WAT03 |

## Phạm vi theo đối tượng

R đề xuất, A có thể chọn, X cần xem xét, X* chưa cấu hình nên mặc định cần xem xét. Ma trận kế thừa Phase 3, áp dụng ở cấp dịch vụ. Chọn ô để xem công việc dự kiến và các điều kiện còn thiếu. Phần cấu hình ngoại lệ từng công việc thuộc bước tiếp theo.

| Loại | SV01 | SV02 | SV03 | SV04 | SV05 | SV06 | SV07 | SV08 | SV09 |
|---|---|---|---|---|---|---|---|---|---|
| AGRICULTURE | R | X | X | X | X* | A | X | X* | X* |
| BUILDING | R | A | R | R | X* | X | X | X* | X* |
| CONSTRUCTION | R | R | A | A | X* | X | X | X* | X* |
| FOREST | A | X | X | X | X* | A | R | X* | X* |
| GREEN_SPACE | R | X | X | X | X* | R | X | X* | X* |
| INDUSTRIAL | R | A | R | R | X* | A | X | X* | X* |
| INFRASTRUCTURE | R | A | A | X | X* | X | X | X* | X* |
| LAND | R | A | X | X | X* | A | X | X* | X* |
| OTHER | R | X | X | X | X* | X | X | X* | X* |
| PARKING | R | A | X | X | X* | X | X | X* | X* |
| SPORTS | R | A | X | X | X* | A | X | X* | X* |
| WATER | R | X | X | X | X* | X | X | X* | X* |
| WHOLE_AREA | R | A | X | X | X* | A | A | X* | X* |

## Tiêu chí nghiệm thu

28 mục ưu tiên và 10 mục hoãn. GEN08 chỉ nhận video, không có tiêu chí đánh giá ảnh. Các mục khác nhận ảnh. EXT01 xét từng ảnh thấy rõ ít nhất một mặt ngoài, xét đủ các mặt ở cấp bộ ảnh. Tiêu chí AI trong bản đề xuất chỉ để rà soát.

| Mã | Mục tiêu | Trạng thái | Tiêu chí cho toàn bộ sản phẩm |
|---|---|---|---|
| AGR01 | Ghi nhận tổng thể lô canh tác | DEFERRED | Nhận diện đường ranh lô và cách bố trí luống. |
| AGR02 | Quan sát độ đồng đều cây trồng | DEFERRED | Thấy rõ khác biệt màu sắc hoặc khoảng trống nếu có giữa các luống. |
| AGR03 | Ghi nhận tuyến tưới tiêu | DEFERRED | Thể hiện các tuyến tưới hữu hình và điểm giao đã chọn. |
| CON01 | Ghi nhận hiện trạng tổng thể công trình | PROPOSED | Nhận diện được các khối công trình và hạng mục đang triển khai. |
| CON02 | Theo dõi tiến độ từng hạng mục | PROPOSED | Thể hiện mốc và phần đã thi công của từng hạng mục cần đối chiếu. |
| CON03 | Ghi nhận khu vực tập kết vật liệu | PROPOSED | Nhìn rõ vị trí tập kết và phạm vi chiếm dụng quan sát được. |
| CON04 | Ghi nhận tuyến ra vào công trường | PROPOSED | Theo dõi được tuyến từ cổng đến các điểm giao đã chọn. |
| CON05 | Chụp đối chiếu theo mốc thi công | PROPOSED | Góc chụp và mốc cố định đủ để so sánh với kỳ trước. |
| EXT01 | Chụp các mặt ngoài công trình | PROPOSED | Mỗi ảnh thấy rõ ít nhất một mặt ngoài. Cả bộ đủ các mặt đã thống nhất. |
| EXT02 | Quan sát bề mặt tường ngoài | PROPOSED | Nhìn rõ kết cấu bề mặt tại vùng cần quan sát, kể cả khi không thấy nứt hoặc bong tróc. |
| EXT03 | Quan sát cửa và chi tiết gắn ngoài | PROPOSED | Nhìn rõ chi tiết được chọn và vị trí tiếp giáp với mặt ngoài. |
| FOR01 | Ghi nhận toàn cảnh lô rừng | PROPOSED | Nhận diện ranh giới lô và các mốc địa hình đặc trưng. |
| FOR02 | Quan sát khoảng trống tán rừng | PROPOSED | Ghi nhận tính liên tục của tán và vị trí khoảng trống nếu có. |
| FOR03 | Ghi nhận dấu hiệu bất thường trong rừng | PROPOSED | Bao quát vùng nghi vấn và ghi rõ dấu hiệu quan sát được hoặc không phát hiện. |
| FOR04 | Ghi nhận đường ranh và lối mở | PROPOSED | Theo dõi được đường ranh theo các mốc đã chọn và lối mở nếu có. |
| GEN01 | Chụp tổng quan đối tượng | PROPOSED | Thấy trọn đối tượng và mốc nhận diện xung quanh. |
| GEN02 | Ghi nhận toàn cảnh khu vực | PROPOSED | Nhìn rõ ranh giới khảo sát và bối cảnh liền kề. |
| GEN03 | Ghi nhận từng phân khu | PROPOSED | Mỗi phân khu đã chọn có góc nhìn nhận diện được vị trí. |
| GEN04 | Chụp vị trí được chỉ định | PROPOSED | Từng vị trí bắt buộc có ảnh rõ và mốc đối chiếu. |
| GEN05 | Quan sát vị trí khó tiếp cận | PROPOSED | Thể hiện phần quan sát được và ghi rõ phần bị che khuất. |
| GEN06 | Ghi nhận chi tiết dấu hiệu bất thường | PROPOSED | Có ảnh định vị và ảnh chi tiết khi phát hiện, hoặc ảnh đủ rõ để ghi nhận không phát hiện. |
| GEN07 | Ghi nhận hiện trạng lúc kết thúc | PROPOSED | Thể hiện đúng khu vực vào cuối đợt, phân biệt với ảnh đầu đợt. |
| GEN08 | Quay video liên tục quanh công trình | PROPOSED | Video liền mạch, đủ thời lượng, bao quát các mặt đã thống nhất. |
| INF01 | Ghi nhận tuyến hạ tầng | DEFERRED | Bao quát đoạn tuyến từ mốc đầu đến mốc cuối. |
| INF02 | Quan sát bề mặt đường | DEFERRED | Nhìn rõ bề mặt đoạn đường và các vị trí cần chú ý. |
| INF03 | Quan sát trụ và điểm liên kết | DEFERRED | Thấy thân trụ và các liên kết lộ thiên theo yêu cầu. |
| INF04 | Ghi nhận mương thoát nước | DEFERRED | Quan sát được lòng mương và các điểm giao dọc đoạn tuyến. |
| LAND01 | Ghi nhận phân bố mảng xanh | PROPOSED | Phân biệt mảng cây, bãi cỏ và đường đi trong khu vực. |
| LAND02 | Quan sát hiện trạng tán cây | PROPOSED | Nhìn rõ màu sắc và độ liền tán của các cụm cây quan tâm. |
| LAND03 | Ghi nhận tình trạng thảm cỏ | PROPOSED | Thể hiện bề mặt cỏ và ranh giới vùng thưa hoặc đổi màu nếu có. |
| LAND04 | Kiểm tra lối đi trong khuôn viên | PROPOSED | Quan sát được mặt đường và các đoạn bị che nếu có. |
| ROOF01 | Ghi nhận bề mặt mái | PROPOSED | Bao quát các phần mái đã chọn, thấy rõ lớp phủ và vùng đọng nước nếu có. |
| ROOF02 | Quan sát thiết bị và kết cấu trên mái | PROPOSED | Nhận diện từng thiết bị đã chọn và điểm tiếp giáp quan sát được. |
| ROOF03 | Quan sát mép mái và mối nối | PROPOSED | Theo dõi được đường mép và mối nối trên đoạn đã yêu cầu. |
| ROOF04 | Quan sát máng thoát nước mái | PROPOSED | Thấy rõ lòng máng và miệng thoát trong phạm vi tiếp cận được. |
| WAT01 | Ghi nhận phạm vi mặt nước | DEFERRED | Thấy đường bờ và mặt nước trong phần diện tích đã chọn. |
| WAT02 | Quan sát vật nổi trên mặt nước | DEFERRED | Thấy rõ bề mặt tại vùng cần quan sát và vật nổi nếu có. |
| WAT03 | Ghi nhận hiện trạng ven bờ | DEFERRED | Theo dõi được đường tiếp giáp giữa đất và nước theo các mốc. |

## Xem trên môi trường thử

- BE bật `ODMS_OBJECTS_ADMIN_ENABLED`, `ODMS_OBJECT_SERVICES_ADMIN_ENABLED`, `ODMS_OBJECT_SERVICES_READ_ENABLED`, `ODMS_OBJECT_CHECKLISTS_ENABLED` cùng một trong hai cờ `ODMS_OBJECTS_WIZARD_ENABLED` hoặc `ODMS_OBJECTS_SCOPE_READ_ENABLED`. Giữ cờ submit tắt.
- FE bật `VITE_ODMS_OBJECTS_ADMIN_ENABLED` và `VITE_ODMS_OBJECT_SERVICES_ADMIN_ENABLED`. Admin mở Dịch vụ → Đối chiếu checklist. API chỉ đọc `GET /api/admin/monitoring-objects/checklist-proposals`.
- Trên DB thử đã nâng cấp Phase 3, chạy `add_checklist_catalog_proposals.sql` trong một giao dịch sau `add_object_services.sql` hoặc để ObjectCatalogSchema nạp theo cờ. Kiểm tra bằng psql với `verify_phase3.sql` và `verify_checklist_catalog_proposals.sql` trong src/main/resources/seeddata/migrations.
- Bản đề xuất lưu riêng theo mã và revision. Khi thay đổi nội dung, tạo revision mới kèm nguồn và liên kết tương ứng. API lấy revision mới nhất theo mã. Tắt cờ checklist để ẩn tính năng mà vẫn giữ lịch sử.
