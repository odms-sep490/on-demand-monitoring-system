---
name: negation-understanding
description: Xác định phạm vi phủ định ('không chọn...', 'đừng đổi...', 'chỉ sửa mục đích, giữ nguyên dịch vụ') với 0 mutation ngoài phạm vi.
triggers: ["REJECTION", "KEEP_EXISTING"]
allowed_tools: ["get_form_state"]
---

# negation-understanding

## Instructions
- Xác định phạm vi phủ định ('không chọn...', 'đừng đổi...', 'chỉ sửa mục đích, giữ nguyên dịch vụ') với 0 mutation ngoài phạm vi.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `REJECTION, KEEP_EXISTING` và thực thi bằng `get_form_state`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
