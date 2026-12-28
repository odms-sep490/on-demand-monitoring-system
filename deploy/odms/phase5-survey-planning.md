# P5-11 và P5-12 · Khảo sát trước báo giá

## Cách thử trên DB tách biệt

Áp dụng manifest `phase5_order_foundation.sql` trên DB thử. Giữ các cờ P5-08 đến P5-10. Bật đồng thời `ODMS_ORDER_V2_SURVEY_ENABLED`, `ODMS_ORDER_V2_APPOINTMENT_ENABLED`, `ODMS_ORDER_V2_REPORT_ENABLED` trên BE theo điều kiện của WorkflowFeatures. FE dùng `VITE_ORDER_V2_ASSIGNMENT_ENABLED=true` và `VITE_ORDER_V2_APPOINTMENT_ENABLED=true`. Các cờ mặc định tắt. Tắt cờ appointment ở cả hai phía để ngừng xử lý mới và giữ lịch sử. Không hạ schema hay xóa lịch đã xác nhận.

## Quyết định theo đối tượng và dịch vụ

- Admin mở Dashboard và tải cấu hình. API GET và POST `/api/order-surveys/policy` lưu từng phiên bản kèm người chỉnh sửa. Mặc định độ phủ 100% (80–100), tuổi biên bản 90 ngày (1–365), khoảng di chuyển 30 phút (0–180), tắt miễn khảo sát.
- Manager mở đơn tại hàng chờ, kiểm tra vùng rồi xem các đối tượng, dịch vụ và đường viền tím của phạm vi đã khảo sát. Địa điểm mới, dịch vụ tùy chỉnh hoặc thiếu căn cứ đều yêu cầu khảo sát. Mỗi dịch vụ có thể giữ khảo sát mới. Muốn thay đổi cần chọn căn cứ tương ứng và ghi lý do.
- Tìm biên bản cùng khách hàng, cùng mục đích, dịch vụ danh mục và nội dung áp dụng tương ứng. So độ phủ trên hình học từng đối tượng. Khi có nhiều ứng viên, ưu tiên trùng hình học rồi đến ngày khảo sát mới nhất. Manager cần kiểm tra lại quyền tiếp cận và điều kiện. Chỉ cho phép miễn nếu Admin bật và hình học khớp chính xác. Khuyến nghị vẫn đưa vào lịch khảo sát.
- BE đối chiếu lại scope, phiên bản, báo cáo gốc, nguồn, điều kiện và quyền khi ghi. Chỉ dùng lần khảo sát thực địa gốc còn hạn. Hạn hiệu lực lấy mốc sớm nhất giữa hạn biên bản, giới hạn tuổi và hạn đánh giá gốc. Không nối chuỗi qua mục đã dùng lại. Biên bản thu hồi hoặc có phiên bản mới không được chọn cho quyết định mới.
- GET và POST `/api/order-intake/{id}/feasibility` dùng policyVersion và choices theo applicationId. Yêu cầu cũ không có choices giữ mặc định khảo sát toàn bộ. Khi còn mục cần khảo sát, đơn sang SURVEY. Khi tất cả đều miễn hoặc dùng lại, đơn sang SCOPE_PREPARATION.
- Xem [biên bản và nháp phương án](phase5-survey-reports.md) để thử soạn, chốt, chia sẻ và hiệu chỉnh biên bản.

## Đặt lịch

Manager mở mục tiêu khảo sát tại hàng chờ. Customer mở chi tiết đơn. GET `/api/order-surveys/{id}/calendar` trả caseId và workflowVersion hiện tại. Chỉ Manager thấy các khoảng bận của mình. POST cùng địa chỉ yêu cầu mã operation mới cho mỗi thao tác, giữ mã và nội dung nếu gửi lại.

1. PROPOSE tạo 1–3 khung giờ tương lai theo thứ tự, không giao nhau, kèm người gặp, nơi gặp, hướng dẫn và hạn trả lời trước hoặc bằng giờ sớm nhất. FE hiển thị và gửi giờ Việt Nam.
2. COUNTER cho phép bên nhận phản đề. Mỗi lượt thay thế toàn bộ đề xuất trước, lưu liên kết previous_id. Khi hết hạn, Manager có thể lập đề xuất mới.
3. CONFIRM dành cho bên nhận, chọn đúng một position còn hiệu lực. OFFLINE chỉ dành cho Manager, ghi một khung giờ và căn cứ thỏa thuận. Trạng thái đơn vẫn là SURVEY.
4. Đề xuất giữ mềm, cho phép nhiều đơn cùng đề xuất một khung giờ. Khi chốt, BE khóa bản ghi Manager, kiểm tra lại xung đột và khoảng di chuyển, ghi một lịch OTHER/SCHEDULED liên kết user_schedules. Các phương án chưa chọn hết giữ chỗ. Trường hợp tranh chấp phải tải lại lịch.
5. Quyền STAFF và lịch Mission giữ nguyên. Đổi lịch, hủy lịch và sự cố thực hiện theo [P5-13](phase5-survey-changes.md).

## Kiểm thử

`deploy/odms/verify_phase5.py` dùng container PostgreSQL riêng, chạy migration hai lần và đối chiếu dữ liệu nguồn. CheckOrderWorkflow kiểm tra quyết định hỗn hợp, hạn gốc, thu hồi, kiểm tra quyền, giữ chỗ, phản đề, xác nhận online và ngoài hệ thống. Phép thử hai khách cùng chốt giờ dùng hai kết nối trên DB trống tạm. FE kiểm tra qua OrderIntake.test.tsx và SurveyCalendar.test.tsx.
