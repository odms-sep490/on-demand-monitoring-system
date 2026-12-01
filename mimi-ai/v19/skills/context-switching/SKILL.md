---
name: context-switching
description: Phân tách câu hỏi tư vấn / giả định khỏi lệnh sửa form; trả lời xong khôi phục đúng bước đang làm.
triggers: ["QUESTION", "CONSULTATION"]
allowed_tools: ["get_available_services", "get_form_state"]
---

# context-switching

## Instructions
- Phân tách câu hỏi tư vấn / giả định khỏi lệnh sửa form; trả lời xong khôi phục đúng bước đang làm.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `QUESTION, CONSULTATION` và thực thi bằng `get_available_services, get_form_state`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
