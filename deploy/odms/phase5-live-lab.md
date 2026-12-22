# Phase 5 · Kiểm thử tích hợp trên máy local

Lượt tiếp theo đã kiểm tra [hai đơn từ tạo nháp đến bàn giao báo giá](phase5-handoff-lab.md) trên lab amd64 riêng.

## Phạm vi

Đã chạy FE build bằng Vite với mock API tắt, Nginx ARM64, Spring Boot JAR trên Java 21 ARM64 và PostgreSQL sao chép trong container tạm. Máy chủ x86-64 dùng QEMU user mode. Kết quả đo phục vụ đối chiếu local, không dự báo hiệu năng máy ARM64 thật.

Chỉ Nginx có cổng host 127.0.0.1:56303. API, DB và dịch vụ cấp khóa chỉ nối mạng Docker nội bộ. Bản sao lấy qua pg_dump đọc nguồn, so dấu vân tay trước migration. Các lượt ghi dùng odms_lab_copy. Trước và sau, 187 bảng nguồn cho cùng kết quả.

Trình duyệt dùng JWT thử thời hạn một giờ với khóa tạo riêng. BE kiểm tra issuer, chữ ký và quyền thật. Không thử đăng nhập Google, Cognito thật hoặc gọi S3, OSM và email. Tài khoản giả cần đủ bản ghi users, user_identities và customer_profiles cho Customer. Khi thiếu liên kết danh tính, lần đầu đọc hàng đợi trả 500. Khi thiếu hồ sơ khách, users/me trả 404. Đã bổ sung fixture trong bản sao. Không thay đổi xác thực của ứng dụng.

## Kịch bản Chromium

1. Đơn gửi sẵn theo test_checklist_snapshot.sql có một đối tượng, hai dịch vụ. Manager trên màn hình 1366 × 900 mở hàng đợi, nhận đơn rồi tải lại. Giao diện hiện kiểm tra sơ bộ.
2. Manager xác nhận bảy nhóm và ghi căn cứ. Tải lại thấy bước kiểm tra tính khả thi. API trả BLOCKED cho khu vực fixture. Nút chuyển sang khảo sát bị vô hiệu hóa.
3. Customer trên màn hình 390 × 844 mở chi tiết trong phiên khác, thấy tiến độ tiếp nhận. API Customer bị chặn 403 khi đọc hàng đợi. Admin đọc được hàng đợi.
4. Hai đơn LAB-603 và LAB-603B đạt FEASIBILITY_REVIEW, phiên bản workflow 2. Mỗi đơn có đúng một CLAIM và một COMPLETE_INITIAL. Đơn thứ hai chạy liên tục từ nhận đến kiểm tra vùng và xem phía khách.
5. Chưa chạy qua UI toàn bộ các bước tạo mới, khảo sát thực địa, thương lượng, ký và chuyển báo giá.

## Đo HTTP qua Nginx

Mỗi ô là p95 (ms) của 40 GET thành công, bỏ cuộc gọi làm nóng. Mỗi đợt đo riêng từng endpoint ở các mức 1, 4 và 8 yêu cầu đồng thời. Tổng 960 lượt đo, không tính yêu cầu kiểm tra quyền và làm nóng. Tải đọc một phiên mỗi vai trò. Không mô phỏng 25 người dùng độc lập.

| Hàng đợi | Manager 1 | 4 | 8 | Tiến độ khách 1 | 4 | 8 |
|---|---:|---:|---:|---:|---:|---:|
| 1 đơn, lượt 1 | 89,3 | 4732,6 | 203,0 | 106,2 | 121,7 | 195,6 |
| 1 đơn, lượt 2 | 64,7 | 67,1 | 274,4 | 104,9 | 75,4 | 337,0 |
| 1 đơn, lượt 3 | 59,1 | 60,4 | 140,0 | 67,7 | 65,9 | 186,5 |
| 25 đơn | 63,8 | 60,3 | 109,7 | 65,5 | 239,9 | 161,3 |

Lượt đầu vượt mục tiêu 800 ms của hàng đợi Manager. Khi đó bản dự phòng còn đang khởi động. Chưa xác định quan hệ nhân quả. Với 25 đơn ở 8 luồng, p50 là 93,7 ms và 103,6 ms, thông lượng tương ứng 84,6 và 72 yêu cầu/giây. Chưa kết luận đạt SLA cho mọi tải.

## Diễn tập quay lại phiên bản trước

- SHA256 ID Docker local rút gọn của API hiện tại và dự phòng là 878454c0967d và 6faf38f52309. Bản dự phòng là JAR thử nghiệm trước khi thêm OrderLifecycle. Web hiện tại 78b43b6ff4b7 và dự phòng 7b15e3351a5a dùng cùng nguồn FE, bản dự phòng tắt deadline và field-request. Cả bốn image đều linux/arm64.
- Sau khi nhận đơn, script lab chuyển proxy đến upstream không tồn tại. GET /api/auth/csrf trả 502. Script thay web và trỏ tới API dự phòng đã làm nóng trên cùng schema. Kiểm tra lại trả 200. Manager và Customer mở lại đơn qua Chromium thành công.
- Khôi phục cặp hiện tại, kiểm tra 200. Dấu vân tay hàng orders, order_workflows và order_workflow_events của LAB-603 giữ nguyên qua cả hai lần chuyển. Manager tiếp tục được quy trình.
- Đây là diễn tập chuyển image bằng script local. Chưa diễn tập đổi digest GHCR bằng updater production, bản FE từ commit trước, hạ schema hay chuyển đổi không gián đoạn. Đừng hạ về bản legacy sau khi đã có đơn mới.

## Chạy lại trong lab tương đương

- Dùng mạng Docker và bản sao tách biệt như trên. Không trỏ proxy vào server hoặc API demo. Cấu hình issuer thử và ba JWT riêng khớp định danh lab-MANAGER, lab-CUSTOMER, lab-ADMIN. Biến ODMS_P5_LAB trỏ đến thư mục riêng chứa ba tệp token theo tên vai trò viết hoa. Không lưu token trong Git.
- FE bật VITE_ORDER_V2_ASSIGNMENT_ENABLED, VITE_ORDER_V2_PROGRESS_ENABLED, tắt VITE_USE_MOCK_API, dùng cùng origin với proxy. Từ FE chạy `node e2e/live/phase5-lab.mjs --claim --review` với LAB-603 mới. Thêm `--second` cho LAB-603B. Bỏ cả hai cờ ghi để xem lại. Dùng PW_CHROMIUM_PATH nếu cần chỉ định Chrome.
- Từ BE chạy `python -B deploy/odms/phase5_lab_load.py` để kiểm tra vai trò và tiến độ. Thêm ODMS_P5_LOAD=1 để đo tải. Chỉ dùng với fixture nêu trên. Các script kiểm tra không tự tạo môi trường.
