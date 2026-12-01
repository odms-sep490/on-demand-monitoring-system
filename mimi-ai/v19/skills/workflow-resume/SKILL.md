---
name: workflow-resume
description: Tự động quay về đúng bước nguồn sau khi sửa xong bước trước, không hỏi lại thông tin đã điền.
triggers: ["RESUME", "CONFIRMATION", "SKIP"]
allowed_tools: ["resume_workflow", "go_next_step"]
---

# workflow-resume

## Instructions
- Tự động quay về đúng bước nguồn sau khi sửa xong bước trước, không hỏi lại thông tin đã điền.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `RESUME, CONFIRMATION, SKIP` và thực thi bằng `resume_workflow, go_next_step`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
