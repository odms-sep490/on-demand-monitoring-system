---
name: manual-ui-sync
description: Đồng bộ liên tục với Application State thật khi người dùng tự bấm chuột song song với nói chuyện.
triggers: ["UPDATE", "NAVIGATE"]
allowed_tools: ["get_form_state"]
---

# manual-ui-sync

## Instructions
- Đồng bộ liên tục với Application State thật khi người dùng tự bấm chuột song song với nói chuyện.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `UPDATE, NAVIGATE` và thực thi bằng `get_form_state`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
