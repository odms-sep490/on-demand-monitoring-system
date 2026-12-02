---
name: ambiguity-resolution
description: Giải quyết đại từ mơ hồ ('cái đó', 'phần trên', 'cái thứ hai') theo ngữ cảnh hoặc hỏi lại 1 câu ngắn, tuyệt đối không đoán bừa.
triggers: ["AMBIGUOUS_REQUEST"]
allowed_tools: ["get_form_state"]
---

# ambiguity-resolution

## Instructions
- Giải quyết đại từ mơ hồ ('cái đó', 'phần trên', 'cái thứ hai') theo ngữ cảnh hoặc hỏi lại 1 câu ngắn, tuyệt đối không đoán bừa.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `AMBIGUOUS_REQUEST` và thực thi bằng `get_form_state`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
