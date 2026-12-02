---
name: interruption-handling
description: Xử lý ngắt lời (barge-in): dừng ngay ElevenLabs TTS, hủy pending submission và tiếp nhận lệnh mới.
triggers: ["INTERRUPTION", "CANCEL"]
allowed_tools: ["stop_tts", "cancel_pending_submission"]
---

# interruption-handling

## Instructions
- Xử lý ngắt lời (barge-in): dừng ngay ElevenLabs TTS, hủy pending submission và tiếp nhận lệnh mới.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `INTERRUPTION, CANCEL` và thực thi bằng `stop_tts, cancel_pending_submission`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
