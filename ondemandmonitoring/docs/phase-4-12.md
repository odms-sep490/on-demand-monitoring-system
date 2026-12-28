# P4-12 · Thao tác hàng loạt trên checklist

## Cách sử dụng

Chỉ bật `ODMS_OBJECT_CHECKLISTS_BULK_ENABLED=true` trong môi trường đã bật nháp V3 của P4-06. Mặc định tắt. Customer mở nháp của mình, chờ lưu xong, chọn **Thao tác hàng loạt** trong bước checklist. Có thể chọn, bỏ chọn, trả lựa chọn về mặc định hoặc sao chép các trường từ một nguồn cùng mã công việc.

1. Chọn công việc và thao tác. Với sao chép, chọn nguồn rồi chọn ý định lựa chọn, định mức bằng chứng đã tùy chỉnh hoặc ghi chú. Sao chép ý định mặc định sẽ dùng quy tắc của đích.
2. Lọc theo loại đối tượng, dịch vụ, trạng thái đã chọn hoặc chưa chọn. Đánh dấu từng đích hoặc chọn tất cả kết quả đã lọc.
3. Xem trước tác động từng đích và tổng đơn. Mặc định giữ tùy chỉnh riêng. Chỉ chọn ghi đè nếu muốn thay các trường đang chọn.
4. Khi có đích không phù hợp, chọn lại hoặc bấm **Chỉ giữ mục sẽ cập nhật**, rồi xem trước lại. Thay đổi bộ lọc, đích, nguồn hoặc lựa chọn ghi đè sẽ hủy xác nhận trước đó.
5. Áp dụng một lần và kiểm tra lại nháp. Có thể hoàn tác toàn bộ lần lưu từ lịch sử của P4-11.

Không chuyển ảnh, POI (kể cả vị trí tương đối), đánh dấu ảnh, yêu cầu riêng, lý do tách hoặc ngoại lệ sang nguồn khác. Không tự thêm dịch vụ. Định mức chung của checklist đã gộp chỉ được thay khi chọn đủ nguồn trong nhóm và lưu ở một nguồn duy nhất.

## API và lưu trữ

Dùng POST `/api/order-drafts/{id}/checklists/draft/preview`, sau đó PUT `/api/order-drafts/{id}/checklists/draft` với cùng version, operationId, choices rỗng, action và confirmation. Action dùng mode BULK, part CHOICES và bulk gồm code, targets (1–100 ID ứng dụng dịch vụ), fields, overwrite, các bộ lọc tùy chọn typeCode, serviceId, selected. Lệnh đặt lựa chọn có selection. Lệnh sao chép dùng sourceId và lấy giá trị từ nháp đã lưu.

BE kiểm tra quyền, trạng thái nháp, các nguồn đang hoạt động, từng nhóm bằng chứng và giới hạn toàn đơn. Kết quả bulkResults phân biệt CHANGED, UNCHANGED, PROTECTED, OUT_OF_SCOPE và INCOMPATIBLE. Chỉ áp dụng nếu tất cả đích đều thay đổi hợp lệ và có confirmation. BE kiểm tra lại trong giao dịch khi lưu.

Không cần migration mới sau P4-11. Dùng lại khóa (draft_id, operation_id) của checklist_change_receipts. Một lần áp dụng ghi một phiên bản và một điểm order_draft_recovery_points với operation_type BULK. Trường conversions lưu mã công việc, ID đích, các trường đã chọn và lựa chọn ghi đè. Không lưu thêm bản sao ảnh hoặc tọa độ. Chạy src/test/resources/sql/verify_checklist_bulk.sql trên DB thử đã migrate để kiểm tra khóa và metadata V3.
