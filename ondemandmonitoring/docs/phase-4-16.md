# P4-16 · Gợi ý chuẩn hóa checklist cho Manager

## Thử trên bản sao

Giữ các điều kiện review P4-14. Trên bản sao V3, đặt `ODMS_OBJECT_CHECKLISTS_AI_ENABLED=true` và `ODMS_OBJECT_CHECKLISTS_AI_PROVIDER=mock`. Mặc định cờ AI tắt và provider là mock. FE đọc lại quyền tính năng từ BE. Không thay đổi cấu hình AI lịch, nguồn lực hay đánh giá ảnh WF-05.

1. Dùng Manager mở một đơn có phiên bản đang được phép duyệt, chọn một mục rồi mở phần hướng dẫn.
2. Nhấn **Gợi ý chuẩn hóa bằng AI** ở đầu ra muốn xử lý. Kết quả thử có nhãn **Mô phỏng**. So sánh với nội dung đang nhập, áp dụng từng trường hoặc bỏ qua.
3. Kiểm tra lại bằng chứng, tiêu chí và các điểm cần quan sát. Các yêu cầu riêng chỉ có ngữ cảnh giới hạn. Khi tách hoặc gộp, gợi ý dựa trên mục đang mở, không tự phân bổ công việc.
4. Nhấn lưu nháp hoặc lưu đề xuất theo P4-14. Luồng xác nhận và kiểm tra điều kiện P4-15 giữ nguyên. Có thể nhập thủ công khi AI tắt, quá thời gian hay trả lời sai định dạng.

## API và dữ liệu

POST `/api/orders/{order}/scope-revisions/{scope}/checklist-review/suggestions` nhận version duyệt, key của mục và outputNumber từ 1 đến 10. BE kiểm tra lại quyền và phiên bản sau lượt xử lý. Gợi ý không cập nhật snapshot, quyết định của Manager hay điều kiện báo giá.

Adapter chỉ nhận loại yêu cầu, tên checklist chuẩn từ danh mục, số ảnh, video, số điểm kiểm tra và số thứ tự đầu ra. Không truyền tọa độ, tệp, ảnh, tên Customer, nội dung tự nhập hay ghi chú nội bộ. Gợi ý là văn bản thuần, được kiểm tra cấu trúc và giới hạn trước khi hiển thị. Manager chịu trách nhiệm kiểm tra tính đúng đắn của nội dung.

Sử dụng bảng `ai_execution_audits` hiện có với feature `CHECKLIST_GUIDANCE`. input_ref ghi phiên bản, khóa mục và số thứ tự đầu ra. output_ref chứa số token đầu vào và đầu ra nếu provider cung cấp. Không lưu prompt, nội dung trả lời thô hoặc bản sao ảnh. Không cần migration. Dùng `verify_checklist_guidance_ai.sql` để kiểm tra cấu trúc và tổng hợp số liệu. Không suy ra chi phí thật từ dữ liệu mô phỏng.

## Tích hợp ngoài

Đợt thử thật cần cấu hình riêng `ODMS_OBJECT_CHECKLISTS_AI_PROVIDER=openrouter`, `ODMS_OBJECT_CHECKLISTS_AI_MODEL` và `ODMS_OBJECT_CHECKLISTS_AI_KEY` trên môi trường được phép. Không đặt khóa trong FE hay repository. Adapter yêu cầu model hỗ trợ JSON, giới hạn 1.000 token đầu ra và timeout HTTP 12 giây. Đợt P4-16 chỉ kiểm thử mô phỏng, không gửi yêu cầu trả phí.
