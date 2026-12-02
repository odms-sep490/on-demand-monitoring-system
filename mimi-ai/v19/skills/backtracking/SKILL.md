---
name: backtracking
description: Lưu checkpoint bước đang làm, quay lại bước chứa trường cần sửa, xác minh và tự quay về bước cũ.
triggers: ["BACKTRACK", "CHANGE_MIND"]
allowed_tools: ["save_checkpoint", "navigate_step", "update_field", "resume_workflow"]
---

# backtracking

## Instructions
- Lưu checkpoint bước đang làm, quay lại bước chứa trường cần sửa, xác minh và tự quay về bước cũ.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `BACKTRACK, CHANGE_MIND` và thực thi bằng `save_checkpoint, navigate_step, update_field, resume_workflow`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
