# P4-06 · Lưu nháp checklist V3

## Mở trên môi trường thử

Dùng DB sao chép đã chạy P4-03. Bật ODMS_OBJECTS_WIZARD_ENABLED, ODMS_OBJECT_SERVICES_READ_ENABLED, ODMS_OBJECT_SERVICES_DRAFT_ENABLED, ODMS_OBJECT_CHECKLISTS_ENABLED và ODMS_OBJECT_CHECKLISTS_DRAFT_ENABLED. FE cần mở trình tạo đối tượng và dịch vụ V2 như P4-04. Giữ ODMS_OBJECT_SERVICES_SUBMIT_ENABLED=false. Chưa phát hành cho môi trường thật.

1. Với V1, xem trước đối tượng và dịch vụ rồi xác nhận chuyển sang V2. Customer cần chọn dịch vụ trước khi tạo checklist. Mở hoặc xem trước không tự nâng phiên bản.
2. Khi V2 đã lưu ở SERVICES_READY, mở Xem trước checklist → Xem trước nâng cấp nháp V3. Kiểm tra khu vực, số đối tượng, dịch vụ và công việc trước khi xác nhận.
3. Nháp V3 có màn hình riêng trong danh sách nháp. Khi sửa, FE đợi 800 ms, kiểm tra lại với BE rồi ghi. Lỗi mạng giữ yêu cầu trong bộ nhớ tab. Thử lại sử dụng cùng operationId. Đóng tab khi chưa lưu có thể mất thay đổi.
4. Nếu phiên bản thay đổi, FE so sánh bản lúc mở, thay đổi cục bộ và bản mới. Gộp các trường độc lập cần người dùng chọn và BE kiểm tra lại. Khi sửa cùng trường, xem lại hai bản trước khi dùng bản máy chủ. Nếu danh mục đã đổi, giữ nguyên dữ liệu và chặn ghi. Tính lại với danh mục mới và giao diện phục hồi nhiều điểm thuộc P4-11.

## API

Nhánh riêng dưới `/api/order-drafts/{id}/checklists/draft` giữ kiểu dữ liệu của API cũ. GET đọc V3 của chính Customer. POST `/preview` nhận version, operationId và choices. PUT cùng nội dung kèm confirmation. Chỉ nhận lựa chọn, không cho khách thay đổi phạm vi, nguồn quy tắc, baseline hoặc phiên bản cấu hình từ ngoài.

V3 giữ phạm vi V2, baseline sinh từ quy tắc lúc nâng, mã công việc, các nguồn và lựa chọn, nhóm bằng chứng, ý định chỉnh sửa từng trường và kết quả xem trước. Giá trị nhập bằng mặc định vẫn là CUSTOMER_SET. So sánh JSONB khi lưu, nội dung không đổi không tăng version, không tạo điểm khôi phục. Biên nhận gần nhất cho phép phát lại đúng thao tác ở phiên bản vừa lưu.

## Migration và kiểm tra

Chạy add_order_drafts_v3.sql sau add_draft_recovery.sql trong giao dịch khởi tạo catalog. Mở rộng CHECK cho V3 tối đa 2 MiB theo octet_length(body::text). Backfill point_id trước khi đổi khóa. FK kép giữ tệp cùng draft, trigger hỗ trợ thao tác ghim tệp V2. Chỉ giữ tối đa 10 điểm khi ghi V3, thời hạn tối đa 24 giờ. Không hạ schema sau khi đã có V3. Trình cũ lọc schema 1/2 nên không thể sửa bản V3.

Trên odms_p2_copy, sao chép test_phase4_v3_migration.sql vào cùng thư mục với các migration. Trong một phiên psql đặt `SET odms.isolated_test='on'` rồi chạy file bằng `-f`. Kịch bản dùng schema riêng, thử backfill và kích thước biên rồi rollback. Kiểm thử ứng dụng trong OrderDraftPostgresTest.explicitUpgradeReplayNoOpAndConcurrentTabs và ChecklistWorkspace.test.tsx. Không chạy script trên DB demo.
