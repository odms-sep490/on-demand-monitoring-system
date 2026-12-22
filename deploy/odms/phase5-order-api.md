# P5-03 · API và kiểm soát thao tác Order

## Hợp đồng đọc

| GET | Phạm vi | Kết quả trong data |
| --- | --- | --- |
| /api/orders/capabilities | Công khai | contractVersion = 1, workflowRead, submit = false. Không có danh sách vai trò, cờ nội bộ, thông tin đơn hoặc cấu hình dịch vụ |
| /api/orders/{orderId}/allowed-actions | Customer sở hữu đơn, Manager đủ quyền hoặc Admin theo vai trò | View của P5-02 đã lọc theo module, gồm hai version, bước, trạng thái, lý do chặn và danh sách thao tác |

Hai API trả Cache-Control no-store. X-Correlation-ID nhận UUID hợp lệ hoặc sinh UUID mới, gắn vào MDC trong thời gian xử lý và trả qua header. Chỉ hai đường dẫn này được bổ sung header vào CORS của các origin cấu hình sẵn. FE gửi mã mới mỗi lần gọi khi trình duyệt hỗ trợ randomUUID.

OrderWorkflowAccess chỉ chạy khi chi tiết có workflow. BE cũ, thiếu capability hoặc contract không được hỗ trợ giữ nguyên màn hình chỉ xem. Đổi đơn sẽ hủy request cũ. Khi hai version, stage hoặc status lệch nhau, FE yêu cầu tải lại và không hiện nút cũ. Không tự phát lại lệnh ghi.

## Điều kiện bật

Các biến sau có dạng ODMS_ORDER_V2_<MODULE>_ENABLED, mặc định false. Cờ tổng ODMS_ORDER_V2_ENABLED yêu cầu bật đọc đối tượng, dịch vụ và checklist của P2–4 cùng schema chính thức. Thiếu bảng hoặc bật snapshot sandbox sẽ đóng đường đọc workflow. Không cần mở gửi đơn để đọc.

| Module | Phụ thuộc và phạm vi |
| --- | --- |
| REVIEW | Quyền review P3 và P4. Là điều kiện chung cho các thao tác bên dưới |
| ASSIGNMENT | Nhận và phân công |
| SURVEY + APPOINTMENT + REPORT | Cần đủ ba cờ cho khảo sát, miễn và tái sử dụng |
| SUPPLEMENT | Yêu cầu và phản hồi bổ sung |
| CONFIRMATION + PROPOSAL | Gửi, đồng ý và yêu cầu chỉnh đề xuất. Kế thừa xác nhận cần CONFIRMATION |
| READINESS | Hoàn tất xem xét cần cả CONFIRMATION và nhóm khảo sát |

Cờ chỉ giới hạn quyền. Quyết định nghiệp vụ vẫn cần kiểm tra bằng handler chuyên môn. Không có API chuyển stage tùy ý. Chưa mở submit, pricing hoặc job đóng đơn, xóa dữ liệu.

## Chống gửi trùng

- Nháp tiếp tục dùng order_scope_submissions. Thao tác workflow dùng order_workflow_operations với khóa (order_id, actor_id, operation_id). operation_id là UUID ổn định giữa các lần thử của một lệnh. Correlation ID nhận diện từng lần gọi riêng.
- Handler nội bộ gọi advance trong giao dịch ghi. Khóa Order và workflow trước khi đọc kết quả, lấy actor từ phiên, kiểm tra lại tư cách tham gia và vai trò. Băm Command bằng cùng hàm với scope, gồm hành động, cả hai version, yêu cầu liên quan và nội dung lệnh. Hạn SLA do server tính, không đưa vào payload của client.
- Cùng khóa và payload trả kết quả trước đó với quyền module hiện tại. Khác payload trả CONCURRENT_UPDATE (409). Người mất quyền nhận ACCESS_DENIED (403). Lệnh mới phải qua kiểm tra cờ, stage, version và Preconditions. Lỗi ghi rollback cùng giao dịch. Không sử dụng receipt làm quyền để thực hiện bước sau.
- Chọn thời hạn dùng lại 7 ngày. Receipt hết hạn không thể phát lại. Lần ghi thành công tiếp theo của cùng actor trên cùng đơn dọn các receipt đã hết hạn. Đơn đã đóng có thể còn dòng hết hạn cho đến đợt retention riêng. Không chạy dọn toàn hệ thống.
- Tích hợp tiếp theo cần gắn correlation cho các route ghi khi chúng được bổ sung. P5-04 sẽ ghi sự kiện và outbox trong giao dịch lần đầu thành công. Các handler có payload riêng phải đưa mọi trường ảnh hưởng tới quyết định vào dấu băm trước khi mở ghi.

## Kiểm tra

Dùng verify_phase5.py theo hướng dẫn P5-01. CheckOrderWorkflow.java dùng phiên tổng hợp và transaction rollback trên hai DB. Kiểm tra retry không gọi lại handler, thay đổi payload, phiên bản cũ, đổi vai trò, Manager khác, actor khác dùng lại UUID, khóa hết hạn, tắt bổ sung và số receipt thực tế.
