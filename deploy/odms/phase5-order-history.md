# P5-04 · Lịch sử Order và hàng đợi thông báo

## Giao dịch

Áp dụng phase5_order_foundation.sql qua psql trên schema nền đã kiểm tra. add_order_workflow_events.sql chạy sau bảng operations. Không tạo sự kiện giả cho Order cũ. P5-07 phải lưu head và checklist trước khi gọi initialize(id, dueAt, operationId) trong cùng giao dịch.

- Sự kiện SUBMITTED mang số 1. Mỗi chuyển bước hợp lệ ghi thêm một sự kiện, số thứ tự bằng workflow_version + 1. Khóa dòng Order và workflow của P5-03 tuần tự hóa các lần ghi. Retry nhận receipt cũ trước bước ghi. Khóa ngoài đối chiếu Order, revision checklist và scope.
- order_workflow_events lưu sự kiện chỉ thêm mới. order_workflow_audit lưu người thực hiện, vai trò, bước trước, mã yêu cầu, ghi chú, operation ID và correlation ID. Bản ghi audit tách khỏi receipt có hạn dùng bảy ngày.
- order_workflow_outbox tạo bản ghi riêng cho từng tổ hợp sự kiện, người nhận, kênh và mốc. Sự kiện nội bộ không gửi. Mốc tạo đơn vẫn dùng hàng chờ quản lý hiện tại. Không gửi thông báo cho chính người thao tác.
- Luồng thông báo cũ dựng feed từ trạng thái và các mốc hợp đồng. Outbox của Auth và hàng dọn file có mục đích riêng. Hàng đợi mới không đổi bảng hay worker của các luồng đó.

## Đọc lịch sử

GET /api/orders/{orderId}/workflow-events?before={sequence} trả tối đa 30 dòng theo thứ tự mới nhất trước, không bao gồm chính mốc before. Trang đầu bỏ tham số này. Customer chủ đơn chỉ đọc PUBLISHED. Manager phải đang phụ trách, Admin có quyền xem dòng nội bộ. Không trả ghi chú, định danh actor, operation, correlation hay JSON audit cho timeline. Khi chọn một mốc, FE mở ScopeHistory chỉ đọc theo scopeRevisionId đi kèm và hiển thị số phiên bản checklist. Không tự chuyển sang phiên bản hiện tại nếu bản cũ không truy cập được.

## Vận hành

Giữ ODMS_ORDER_V2_ENABLED và ODMS_ORDER_V2_NOTIFICATION_ENABLED tắt mặc định. Worker cần cả hai cờ và quyền đọc workflow. Mỗi lượt mặc định cách nhau 30 giây, xử lý tối đa 20 bản ghi mỗi kênh. Claim bằng SKIP LOCKED, hạn giữ 5 phút. Ghi nhận kết quả chỉ khi còn giữ đúng lease. Kiểm tra lại chủ đơn, người phụ trách, tài khoản và vai trò trước khi chuyển thông báo và khi đọc feed.

IN_APP sử dụng các bản ghi đã giao trong feed hiện có. EMAIL chỉ xếp cho yêu cầu Customer phản hồi có hạn. Dự án chưa có adapter gửi email Order. Khi thiếu bean WorkflowOutbox.EmailSender, bản ghi EMAIL chờ và không tiêu hao lượt thử. Khi bổ sung adapter, phải chống gửi trùng theo Delivery.id và đặt timeout ngắn hơn thời gian giữ lease. Không gửi nếu yêu cầu đã được thay thế hoặc đã trả lời. Lỗi vận chuyển được thử lại sau 1, 2, 4, 8 phút, lỗi lần thứ 5 chuyển FAILED. Không gộp gửi email vào giao dịch Order.

## Kiểm thử cô lập

Dùng verify_phase5.py của P5-01 cùng CheckOrderWorkflow.java. Kết nối thứ hai kiểm tra không nhìn thấy dữ liệu chưa commit. Kịch bản dùng email giả lỗi lần đầu, thành công lần sau với cùng mã giao. Kiểm tra quyền Customer và Manager, mất quyền, chống trùng, khóa lịch sử, phân trang, rollback theo savepoint và rollback toàn bộ. Không bật dịch vụ nền trên DB demo.
