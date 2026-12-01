---
name: state-recovery
description: Khôi phục trạng thái bản nháp nhất quán sau lỗi API/STT/LLM hoặc hủy thao tác giữa chừng.
triggers: ["CANCEL", "INTERRUPTION", "CLEAR"]
allowed_tools: ["get_form_state", "restore_snapshot"]
---

# state-recovery

## Instructions
- Khôi phục trạng thái bản nháp nhất quán sau lỗi API/STT/LLM hoặc hủy thao tác giữa chừng.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `CANCEL, INTERRUPTION, CLEAR` và thực thi bằng `get_form_state, restore_snapshot`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
