# P4-04 · Xem trước checklist theo đối tượng

## Thử trên bản sao

Dùng cấu hình thử P4-02 và P4-03, bật wizard, đọc dịch vụ, nháp dịch vụ V2 và ODMS_OBJECT_CHECKLISTS_ENABLED. Không bật submit. Trong môi trường thử cần có dịch vụ đang hoạt động, không bị chặn và quy tắc đã phát hành. Không dùng đề xuất chưa phát hành làm dữ liệu thay thế.

1. Admin phát hành GEN01 cho hai dịch vụ phù hợp với BUILDING. Chọn bắt buộc ở dịch vụ đầu và đề xuất ở dịch vụ thứ hai.
2. Customer chọn cả hai dịch vụ cho Alpha, một dịch vụ cho Beta. Sau khi xác nhận và lưu xong, bấm Xem trước checklist.
3. Alpha có một GEN01 với hai nguồn. Beta có GEN01 riêng. Bỏ nguồn đề xuất không làm mất nguồn bắt buộc. Nếu dịch vụ không còn việc đã chọn, màn hình báo cần chọn việc hoặc tư vấn.
4. Tách nguồn kèm lý do, bỏ tách hoặc đặt lại để thử lại. Đóng màn hình sẽ mất lựa chọn thử. Không ghi V3, thay giá hay tạo snapshot.

## Hợp đồng

POST `/api/order-drafts/{id}/checklists/preview` chỉ dành cho CUSTOMER. Gửi version và choices, ban đầu là mảng trống. Mỗi thay đổi gồm applicationId, code, intent (DEFAULT, SELECTED, DESELECTED) và splitReason tùy chọn. Gửi lại toàn bộ thay đổi trong lần xem tiếp. Backend đọc nháp thuộc tài khoản hiện tại, kiểm tra phiên bản, xác minh dịch vụ và truy vấn published_service_checklist_rules theo lô trong cùng giao dịch chỉ đọc. Dùng schema P4-03, không có migration mới.

Kết quả gồm tasks, uncovered và advice. Mỗi task giữ nguồn theo applicationId và ruleId. Quy tắc theo loại ghi đè mặc định. Thiếu câu trả lời điều kiện cần tư vấn. Khác đối tượng, mã, revision, mục đích, phạm vi, ghi chú, kết quả, điểm, tệp hoặc sản phẩm yêu cầu thì giữ riêng. Tên tương tự chỉ tạo cảnh báo. Việc gộp số lượng và thời lượng thuộc P4-05.
