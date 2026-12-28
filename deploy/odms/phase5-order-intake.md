# P5-08 đến P5-11 · Tiếp nhận, kiểm tra và chuyển khảo sát

## Phạm vi thử nghiệm

Dùng manifest `phase5_order_foundation.sql` trên DB thử sau khi chuẩn bị P5-07. Giữ các cờ đọc và đánh giá checklist, dịch vụ, đối tượng. Bật `odms.order-v2.enabled`, `odms.order-v2.review-enabled`, `odms.order-v2.assignment-enabled` trên BE và build FE với `VITE_ORDER_V2_ASSIGNMENT_ENABLED=true`. Tắt cờ assignment để dừng API tiếp nhận. Giữ nguyên bảng lịch sử. Cờ khảo sát, lịch hẹn và biên bản phải cùng bật để thử chuyển sang SURVEY. Chưa bật các cờ này trên môi trường demo.

## Kiểm tra quyền và phiên bản

- Admin mở Dashboard, Manager mở hàng chờ. GET `/api/order-intake` nhận filter ALL, MINE, FREE hoặc INBOX và page từ 0. Mỗi trang tối đa 25 đơn. Tải là số workflow đang xử lý theo Manager.
- POST `/api/order-intake/{id}` nhận mã operation, version của đơn, workflowVersion, scope và action. Khi thử lại cùng thao tác phải giữ nguyên operation và dữ liệu. Khi xảy ra xung đột cần tải lại đơn.
- CLAIM hoặc ASSIGN mở phân công. OFFER giữ người cũ phụ trách. ACCEPT chuyển quyền, DECLINE và WITHDRAW giữ nguyên quyền. OVERRIDE dành cho Admin. Mọi quyết định ngoài tự nhận đơn đều cần lý do.
- GET `/api/order-intake/{id}/comparison` chỉ so đơn cùng khách, giao vùng, tối đa 10 kết quả. CLARIFY và DUPLICATE chỉ ghi nhận nội bộ. CLEAR cần đủ bảy nhóm. Các bước phát hành yêu cầu và từ chối thuộc P5-19 và P5-24.
- GET `/api/order-intake/{id}/feasibility?scope=…` tra cứu vùng sau khi Manager chủ động mở. POST vào cùng đường dẫn kiểm tra lại trước khi lưu. Mỗi đối tượng cần điều kiện, quyền tiếp cận, người chịu trách nhiệm và tác động chi phí. Hạn đánh giá tính theo ngày Việt Nam. Vùng bị chặn, chưa xác minh hoặc có cảnh báo chỉ lưu để xem lại. Hệ thống giữ nguyên hình học gốc.
- Khi yêu cầu khảo sát, BE lấy tất cả cặp đối tượng và dịch vụ từ revision đã khóa. GET `/api/order-intake/{id}/feasibility/survey?scope=…` trả các mục tiêu cho Manager hiện tại. Quyết định miễn, tái sử dụng và lịch hẹn được mô tả trong [P5-11 và P5-12](phase5-survey-planning.md). Không tạo giấy phép, nhiệm vụ hoặc báo giá.

## Kiểm thử

Chạy `deploy/odms/verify_phase5.py` theo hướng dẫn P5-01. Kịch bản JDBC dùng dữ liệu tổng hợp trong giao dịch rollback trên bản sao. Riêng thử tranh nhận đơn cần hai kết nối nhìn thấy cùng dữ liệu đã commit nên chỉ chạy trên DB trống tạm trong container dùng một lần. Dịch vụ kiểm tra vùng được mô phỏng.
