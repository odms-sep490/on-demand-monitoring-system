# P4-09 · Vị trí quan sát

Mở nháp V3, chọn đối tượng trong **Vị trí quan sát**. Hình vẽ dùng cùng phép chiếu với trình sửa đối tượng. Vẽ từng đỉnh tuyến hoặc vùng, chọn một điểm, chọn toàn đối tượng hoặc mô tả theo mặt, hướng, tầng. Vị trí này là mục tiêu quan sát. Lập kế hoạch bay vẫn quyết định waypoint.

## Dữ liệu

Khi BE trả `poiSchema=1`, dùng `pois` trong lệnh xem trước và lưu. Mỗi POI có ID riêng, một objectId và các liên kết theo applicationId, có thể giới hạn bằng code công việc. Mỗi liên kết chọn vai trò REFERENCE, PRIORITY hoặc REQUIRED và chính sách SHARED, SEPARATE hoặc MANAGER. Sửa riêng cấp ID mới cho liên kết được tách. Để tránh mất liên kết tư vấn, cần chuyển yêu cầu tư vấn trước khi gỡ vị trí nó đang dùng.

Tọa độ theo thứ tự kinh độ, vĩ độ. Vùng gửi các đỉnh không lặp điểm đóng. BE khép vòng và kiểm tra toàn hình bằng PostGIS, kể cả lỗ trong vùng. Không cho vượt phạm vi đơn. Lệch đối tượng đến 3 m cần xác nhận, trên 3 đến 10 m cần xem xét, xa hơn bị từ chối. Hai điểm gần nhau hoặc cùng tọa độ không tự gộp. Giới hạn 5 mỗi dịch vụ và công việc, 15 mỗi đối tượng, 250 mỗi đơn. Tuyến tối đa 50 đỉnh và vùng 100.

Nháp lưu trong JSONB với phiên bản chung, mã thao tác và điểm khôi phục của P4-06. Bỏ trường pois giữ dữ liệu cũ. Mảng rỗng là gỡ hết. Khi chưa có trường này, ánh xạ focus point V2 theo ID gốc và mặc định PRIORITY, SHARED. Dữ liệu V2 gốc được giữ nguyên. POI chỉ tham khảo không tính vào số ảnh theo điểm.

## Database

Chạy add_monitoring_pois.sql sau add_scope_services.sql, sau đó verify_monitoring_pois.sql. ObjectCatalogSchema xử lý migration khi bật catalog checklist và đọc dịch vụ. Không tự bật cờ. Các bảng định danh, phiên bản, liên kết dùng cho snapshot theo revision của P4-13. View order_service_observation_targets đọc cả điểm cũ và bản đã chuyển, ưu tiên phiên bản mới. Không ghi snapshot khi lưu nháp.

Kiểm thử với OrderDraftPostgresTest, ChecklistPreviewTest, PoiPanel.test.tsx và bộ test objectChecklists trên DB tạm.
