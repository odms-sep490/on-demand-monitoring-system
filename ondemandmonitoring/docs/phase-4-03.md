# P4-03 · Quy tắc checklist của Admin

Dùng các cờ và môi trường thử của [P4-02](phase-4-02.md). Giữ tắt submit. Từ Dịch vụ → Đối chiếu checklist, chọn ô dịch vụ và loại đối tượng, chọn Cấu hình quy tắc trong công việc. Chọn phạm vi trước khi sửa. Khi đổi phạm vi, trình soạn tải lại dữ liệu đã lưu.

## Phạm vi

- Mỗi cặp hồ sơ và mã công việc có một mặc định dịch vụ và có thể ghi đè theo từng loại. Quy tắc riêng ưu tiên. Ngừng áp dụng quy tắc riêng trả về mặc định. Chọn Không áp dụng nếu muốn loại công việc thay vì kế thừa.
- Ràng buộc bằng chứng cho mỗi công việc là 1 ≤ tối thiểu ≤ mặc định ≤ tối đa. Cảnh báo trên 20 ảnh, 3 video hoặc 120 giây mỗi video. Chặn trên 50 ảnh, 5 video hoặc 300 giây. Ảnh không nhận thời lượng.
- Quy tắc có điều kiện chỉ dùng trường gắn với loại đối tượng. Hỗ trợ bằng với boolean, mã một lựa chọn và số. Hỗ trợ ≥ hoặc ≤ với số. Đúng là bắt buộc, sai là không áp dụng, thiếu dữ liệu là cần tư vấn. Không chạy biểu thức tự do.
- Chỉ phát hành định nghĩa ưu tiên thuộc dịch vụ thí điểm, có loại hoạt động và không bị chặn. Phát hành quy tắc không kích hoạt hồ sơ dịch vụ. Tạo nháp cho hồ sơ hoãn để chuẩn bị. Không thay đổi dữ liệu Customer, snapshot, giá hoặc trạng thái Order.
- Đánh dấu công việc cùng mã hoặc tên có hệ số Dice theo tập từ từ 0,75. Cảnh báo khi khoảng số lượng hoặc thời lượng không giao nhau. Đây là cảnh báo để rà soát, chưa thực hiện gộp hoặc tính giới hạn toàn đơn.

## API và lưu trữ

Chỉ ADMIN. GET `/api/admin/monitoring-objects/checklist-rules` nhận profileId, code, revision và typeCode tùy chọn. Trả quy tắc đang phát hành, mặc định kế thừa, 20 sự kiện gần nhất và trường có thể dùng. POST vào đường dẫn trên thêm `/preview` để xem trước. PUT vào đường dẫn gốc với cùng nội dung, version và previewToken để xác nhận. Khi có xung đột, tải lại cấu hình và xem trước lần nữa.

Migration `add_service_checklist_rules.sql` chạy sau `add_checklist_catalog_proposals.sql`. Bảng service_checklist_object_rules chỉ ghi thêm sự kiện kèm tài khoản và thời gian. View published_service_checklist_rules lấy sự kiện gần nhất trừ nháp rồi loại các bản ngừng áp dụng. View service_checklist_rule_sources đối chiếu với service_checklists qua mã gốc và dịch vụ đã liên kết. Chưa sửa cấu trúc bảng cũ hoặc tự tạo liên kết thiếu.

## Kiểm thử

Trên bản sao odms_p2_copy đã nâng cấp, chạy migration hai lần, kiểm tra lại verify_phase3.sql và verify_checklist_catalog_proposals.sql. Trong cùng phiên psql đặt `SET odms.isolated_test='on'` rồi chạy src/test/resources/sql/test_phase4_rule_lifecycle.sql. Test tự rollback. Chạy ChecklistCatalogPostgresTest với cấu hình cô lập P4-00 và Vitest thư mục ServiceConfig. Không chạy script thử trên DB đang dùng.
