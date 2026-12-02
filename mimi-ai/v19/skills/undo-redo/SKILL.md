---
name: undo-redo
description: Hoàn tác/làm lại trên snapshot đầy đủ (step, form, map, price, validation); khóa hoàn tác với đơn đã gửi.
triggers: ["UNDO", "REDO"]
allowed_tools: ["undo_snapshot", "redo_snapshot", "restore_field"]
---

# undo-redo

## Instructions
- Hoàn tác/làm lại trên snapshot đầy đủ (step, form, map, price, validation); khóa hoàn tác với đơn đã gửi.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `UNDO, REDO` và thực thi bằng `undo_snapshot, redo_snapshot, restore_field`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
