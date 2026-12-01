---
name: form-correction
description: Sửa đổi trực tiếp bất kỳ trường nào trên 6 bước form mà không làm mất dữ liệu các trường khác.
triggers: ["UPDATE", "CORRECT_PREVIOUS", "CLEAR"]
allowed_tools: ["select_service", "select_flight_purpose", "update_description", "update_field", "clear_field"]
---

# form-correction

## Instructions
- Sửa đổi trực tiếp bất kỳ trường nào trên 6 bước form mà không làm mất dữ liệu các trường khác.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `UPDATE, CORRECT_PREVIOUS, CLEAR` và thực thi bằng `select_service, select_flight_purpose, update_description, update_field, clear_field`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
