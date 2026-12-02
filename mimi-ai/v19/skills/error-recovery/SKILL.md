---
name: error-recovery
description: Xử lý lỗi LLM/STT/TTS/API 4xx-5xx/Geocoding có retry giới hạn, không báo thành công giả và không reset form.
triggers: ["CANCEL", "INTERRUPTION"]
allowed_tools: ["get_form_state", "retry_bounded"]
---

# error-recovery

## Instructions
- Xử lý lỗi LLM/STT/TTS/API 4xx-5xx/Geocoding có retry giới hạn, không báo thành công giả và không reset form.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `CANCEL, INTERRUPTION` và thực thi bằng `get_form_state, retry_bounded`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
