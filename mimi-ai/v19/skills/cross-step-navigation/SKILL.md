---
name: cross-step-navigation
description: Điều hướng thông minh giữa 6 bước dựa trên trường đích mà không bắt người dùng bấm Quay lại thủ công.
triggers: ["NAVIGATE", "BACKTRACK"]
allowed_tools: ["go_next_step", "go_previous_step", "navigate_step"]
---

# cross-step-navigation

## Instructions
- Điều hướng thông minh giữa 6 bước dựa trên trường đích mà không bắt người dùng bấm Quay lại thủ công.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `NAVIGATE, BACKTRACK` và thực thi bằng `go_next_step, go_previous_step, navigate_step`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
