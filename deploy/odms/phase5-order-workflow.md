# P5-02 · Workflow và quyền xử lý

## Ranh giới triển khai

Chạy manifest phase5_order_foundation.sql trên schema nền sau khi đã kiểm chứng bản sao. File add_order_workflows.sql chạy sau enforce_order_models.sql. Không khởi động ứng dụng với quyền tạo lại schema. Đơn cũ không được tạo workflow tự động.

OrderWorkflowService chỉ có mặt khi thuộc tính Spring `odms.order-v2.enabled` là true. Mặc định tắt. GET /api/orders/{orderId} có thêm workflow tùy chọn cho đơn nhiều dịch vụ. Legacy, BE cũ hoặc đơn chưa có workflow giữ nguyên cách đọc. Không có endpoint chuyển bước mới trong P5-02. UI nhận thông tin bước tiếp theo, giữ nút vô hiệu hóa khi chưa có handler.

## Chuyển bước

| Bước | Chủ thể và đường đi |
| --- | --- |
| SUBMITTED | PENDING. Manager tự nhận hoặc Admin phân công Manager hoạt động |
| INITIAL_REVIEW | UNDER_REVIEW. Manager phụ trách hoàn thành sơ bộ |
| FEASIBILITY_REVIEW | Yêu cầu khảo sát, miễn hoặc tái sử dụng theo quyết định đã kiểm tra |
| SURVEY | Hoàn tất khảo sát để chuẩn bị phạm vi |
| SCOPE_PREPARATION | Đề xuất cho khách hoặc kế thừa xác nhận có căn cứ |
| WAITING_CUSTOMER_RESPONSE | INFORMATION dùng NEEDS_INFO và quay lại bước đã lưu. PROPOSAL giữ UNDER_REVIEW, yêu cầu sửa quay về chuẩn bị, đồng ý sang xác nhận |
| SCOPE_CONFIRMATION | Manager hoàn tất kiểm tra hoặc trả về bước cần đánh giá lại |
| READY_FOR_QUOTATION | Giữ UNDER_REVIEW. Có thể quay lại đánh giá khả thi, khảo sát hoặc chuẩn bị phạm vi |
| FINISHED | REJECTED hoặc CANCELLED, lưu người thực hiện, thời điểm và lý do. Chặn chuyển tiếp |

REQUEST_INFO mở tại sơ bộ, khả thi, khảo sát hoặc chuẩn bị phạm vi. Cả hai loại phản hồi phải khớp request_id. Không dùng review_by làm người đang phụ trách. Chỉ chủ đơn được phản hồi. Admin không thay thế Manager hoặc Customer. Không mặc định chọn thao tác hủy, từ chối hay mở lại đánh giá làm nút chính.

## Tích hợp ở các task sau

- P5-03 cần ghép quyền ở mức stage với capability, kiểm tra dữ liệu chuyên môn và idempotency. availableActions hiện mô tả quyền theo bước. Không mở API nhận trực tiếp Command hoặc cho client tự cung cấp kết quả kiểm tra.
- P5-04 bổ sung audit và outbox trong giao dịch dùng chung. P5-02 không phát sự kiện hoặc tạo lịch sử giả.
- P5-07 gọi initialize sau khi flush đơn mới trong cùng giao dịch. P5-08 trở đi gọi advance trong giao dịch hiện có, khóa Order và workflow, kiểm tra phiên bản riêng. Preconditions phải xác minh yêu cầu, căn cứ, thời hạn và ngoại lệ theo từng nghiệp vụ. Không dùng đối tượng JPA đã nạp trước khi cập nhật JDBC để ghi tiếp mà chưa refresh.
- Hạn SLA được truyền từ chính sách phía server. Chưa có job quá hạn hoặc quyết định tự động. Các màn hình đọc không tự suy quyền từ OrderStatus.

## Kiểm chứng

- OrderWorkflowTest bao phủ chín bước, hai loại chờ, hai version, quyền theo chủ thể và các chuyển bước không hợp lệ.
- verify_phase5.py dùng CheckOrderWorkflow.java trên bản sao và schema trống. Phiên xác thực giả lập, JDBC thật. Kiểm tra lệnh bị chặn, nhận đơn, yêu cầu thông tin, trả lời, hủy và rollback. Test SQL chặn thiếu workflow, trùng workflow, trạng thái không khớp và thiếu phiếu.
- BE đạt 124 test liên quan, FE đạt 84 test liên quan. Các bộ này không thay thế kiểm thử toàn hệ thống và đăng nhập thật.
