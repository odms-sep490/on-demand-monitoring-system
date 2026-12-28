# P5-07 · Gửi và sửa Order trước khi tiếp nhận

## Bật thử và tắt ghi

Áp dụng manifest phase5_order_foundation.sql trước khi bật. Giữ các cờ P5-06, bật ODMS_ORDER_V2_SUBMIT_ENABLED trên BE và VITE_ORDER_V2_SUBMIT_ENABLED khi build FE. Cả hai mặc định tắt. Không dùng chế độ snapshot sandbox. Kiểm tra GET /api/orders/capabilities trả workflowRead và submit cùng bằng true. Tắt cờ submit khi cần ngừng gửi mới. Không hoàn tác migration hay xóa lịch sử. Duyệt nội dung cam kết của P5-06 trước khi cho khách sử dụng.

## Quy trình

1. Khách hoàn tất checklist V3, nhập ngày và giờ địa phương, thông tin tiếp cận, đính kèm giấy tờ nếu cần và rà soát lại. Giờ kết thúc phải sau giờ bắt đầu. Nháp cũ chưa có giờ cần bổ sung và xác nhận lại.
2. POST /api/order-drafts/{id}/submit-v3 nhận version, revision của preflight, operationId, orderVersion và confirmChanges. Lần đầu orderVersion để null và confirmChanges là false. Không nhận body của Order do trình duyệt tự tạo.
3. Dùng khóa giao dịch theo người gửi và mã thao tác, khóa vòng tài liệu và nháp, kiểm tra lại dữ liệu P1–4 và dấu xác nhận. Bản ghi order_submission_sources gắn duy nhất một nháp với một Order. Bảng order_submission_receipts giữ nội dung đã gửi, phạm vi nguồn và phiên bản checklist. Gửi lại cùng thao tác và cùng dữ liệu trả biên nhận cũ.
4. Khi mất kết nối, GET /api/order-drafts/{id}/receipt/{operation} chỉ trả kết quả cho chủ đơn. Trình duyệt giữ mã nháp và mã thao tác trong sessionStorage, không lưu hồ sơ hoặc giấy tờ. Khi có biên nhận, mở chi tiết theo orderId.
5. POST /api/orders/{order}/pending-revision?version=0 mở phiên bản nháp kế tiếp từ chi tiết Order. Khách sửa trong trình chỉnh checklist V3, rà soát thông tin và xác nhận gửi bản sửa. Tài liệu của vòng cũ vẫn nằm trong hồ sơ đã gửi. Đính kèm lại giấy tờ cần cho vòng mới. Ghi bản sửa chỉ khi phiên bản Order và head còn đúng, trạng thái PENDING, bước SUBMITTED và chưa có Manager.
6. Lưu bản sửa tăng cả phiên bản Order và workflow. Sự kiện CUSTOMER_REVISED gắn với scope và checklist mới. Bản cũ giữ nguyên. Mỗi Order chỉ có một execution plan ban đầu.

## Tệp và kiểm thử

Ảnh tham khảo dùng lại order_scope_files và ScopePhotoStore để chuyển sang khóa lâu dài và thử lại khi lỗi. Tệp P5-05 nằm sẵn dưới orders/files và được giữ bằng vòng đã chốt. Sau khi gửi, Customer của đơn và Manager phụ trách được đọc thông qua kiểm tra liên kết của biên nhận.

OrderDraftPostgresTest.liveSubmission kiểm tra rollback, gửi đồng thời, đọc lại kết quả, chỉnh sửa, lịch sử và cạnh tranh với tiếp nhận trên PostgreSQL tạm. CheckOrderWorkflow chạy trên bản sao và DB sạch, dùng giao dịch rollback để kiểm tra biên nhận, quyền truy cập và execution plan. SubmitOrder.test.tsx kiểm tra khôi phục sau timeout, chống nhấn hai lần và xác nhận sửa khi version bằng 0.
