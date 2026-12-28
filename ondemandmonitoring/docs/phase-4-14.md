# P4-14 · Manager xem xét checklist

## Kích hoạt trên bản sao

Chạy các bước P4-13 trước. Sau `project_checklist_snapshot.sql`, áp dụng `add_checklist_review.sql` trong một giao dịch. Script yêu cầu view `odms_review_feed` của P3 và danh mục quy tắc đã công bố. Script không tạo quyết định cho Order cũ.

Trên BE thử nghiệm bật đọc phạm vi hoặc wizard, `ODMS_OBJECT_SERVICES_READ_ENABLED`, `ODMS_OBJECT_SERVICES_REVIEW_ENABLED`, `ODMS_OBJECT_CHECKLISTS_ENABLED` và `ODMS_OBJECT_CHECKLISTS_REVIEW_ENABLED`. FE dùng cấu hình công khai của BE. Tắt cờ review checklist để ẩn giao diện và gỡ endpoint sau khi khởi động lại. Giữ lịch sử đã lưu.

## Phạm vi xử lý

Manager mở màn hình duyệt đơn có snapshot V3. Endpoint GET và POST dùng chung đường dẫn `/api/orders/{order}/scope-revisions/{scope}/checklist-review`. BE kiểm tra vai trò và quyền xem đơn. Chỉ cho ghi trên phiên bản hiện hành của đơn PENDING hoặc UNDER_REVIEW. Ghi chú nội bộ chỉ trả qua API Manager.

Mỗi thao tác gửi version hiện tại và operationId mới. Khi mất phản hồi, gửi lại đúng nội dung và operationId hoặc tải lại dữ liệu. Nếu version đã thay đổi, tải lại và kiểm tra trước khi quyết định tiếp. Sự kiện lưu người thực hiện, thời gian và thao tác. Các dòng đề xuất cùng version ghi nhận từng nguồn trong nhóm. Không sửa snapshot hoặc thay thế lịch sử.

- Chọn tối đa 50 mục tiêu chuẩn chưa xử lý để xác nhận nhóm. Các mục rủi ro cần được xem riêng. Gộp chỉ tạo đề xuất cùng đối tượng. Xác nhận hướng dẫn gộp giữ mục đầu làm nguồn chính. Muốn sửa riêng phải mở lại toàn nhóm.
- Lưu nháp cho phép thiếu tiêu chí. Đề xuất hoàn chỉnh cần lý do, bước thực hiện, đầu vào, bàn giao và tiêu chí nghiệm thu cho từng đầu ra. Tách thành 2–10 mục. Đổi dịch vụ chỉ tham chiếu dịch vụ có trên cùng đối tượng. Liên kết thư viện dùng quy tắc đã công bố. Mọi phương án ngoài chuẩn hóa đều yêu cầu khách phản hồi phạm vi.
- Xác nhận áp dụng cho hướng dẫn đã lưu. Chỉnh phương án tạo phiên bản hướng dẫn mới và bỏ xác nhận trước đó. Yêu cầu bổ sung phải nêu lý do và trường cần trả lời. Không từ chối mục khả thi cuối cùng.

P4-14 chỉ lưu quyết định nội bộ. Xác nhận hướng dẫn không thay thế đồng ý của Customer. P4-15 sẽ xử lý gom yêu cầu, kiểm tra điều kiện trước báo giá và chuyển tiếp phạm vi. Không gửi thông báo, đổi trạng thái Order, tạo báo giá, Mission hoặc hợp đồng tại đây.
