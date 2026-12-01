---
name: description-editing
description: Phân biệt APPEND, REPLACE, REMOVE_PART, PARTIAL_EDIT, REWRITE_PRO, SHORTEN và RESTORE trên ô mô tả.
triggers: ["APPEND", "REPLACE", "REMOVE", "UPDATE"]
allowed_tools: ["update_description", "clear_field"]
---

# description-editing

## Instructions
- Phân biệt APPEND, REPLACE, REMOVE_PART, PARTIAL_EDIT, REWRITE_PRO, SHORTEN và RESTORE trên ô mô tả.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `APPEND, REPLACE, REMOVE, UPDATE` và thực thi bằng `update_description, clear_field`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
