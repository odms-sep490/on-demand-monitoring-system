# P4-07 · Customer chọn công việc

Sau khi lưu dịch vụ, Customer có thể xem trước và xác nhận chuyển nháp sang V3 theo P4-06. Bước chọn công việc hiển thị từng đối tượng, các nguồn dịch vụ của công việc hợp nhất, tổng bằng chứng, vị trí và ảnh tham khảo. Customer có thể dùng mặc định cho cả đơn, lọc công việc hoặc đặt lại theo nguồn, công việc, đối tượng hay toàn bộ nháp.

## Cấu hình

Giữ các cờ hiện có của P4-06. Để ghi nháp cần bật đồng thời `odms.objects.wizard-enabled`, `odms.object-services.read-enabled`, `odms.object-services.draft-enabled`, `odms.object-checklists.enabled` và `odms.object-checklists.draft-enabled`. Không tự bật cờ hoặc phát hành quy tắc.

Admin cấu hình `policy.library` trên quy tắc tùy chọn theo dịch vụ và loại đối tượng. Quy tắc cũ mặc định là `SERVICE_ONLY`. `ADD_ON_ALLOWED` cho phép thêm từ thư viện, `REVIEW_REQUIRED` đánh dấu cần xem xét khi chọn, `INTERNAL_ONLY` ẩn với Customer. Với công việc bắt buộc, kể cả khi điều kiện đã kích hoạt, `allowException` cho phép gửi lý do yêu cầu ngoại lệ. Công việc vẫn bắt buộc trong lúc chờ xử lý.

## Lưu và xác nhận

Tái sử dụng JSONB của nháp V3, phiên bản và mã thao tác. Ghi chú và lý do gắn theo cặp ứng dụng dịch vụ và mã công việc trong `choices`. Khi bỏ nguồn đề xuất 6 ảnh, nguồn bắt buộc 4 ảnh còn lại quyết định mức mặc định. Lựa chọn riêng 10 ảnh được giữ nếu hợp lệ. BE từ chối mã nhóm bằng chứng ngoài phạm vi.

Lệnh lưu với `ready=true` kiểm tra lại toàn bộ nháp. Lỗi chặn cần được giải quyết và cảnh báo cần `acceptWarnings=true`. Thành công lưu `CHECKLISTS_READY` trong body. Chỉnh sửa tiếp đưa bước về `CHECKLISTS`. Xác nhận này không gửi Order, tạo báo giá hoặc thay đổi trạng thái Mission.
