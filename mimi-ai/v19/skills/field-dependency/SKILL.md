---
name: field-dependency
description: Kiểm tra đồ thị phụ thuộc thực tế sau mỗi thay đổi; giữ nguyên trường phụ thuộc còn hợp lệ, chỉ báo trường bị ảnh hưởng.
triggers: ["UPDATE", "CHANGE_MIND", "MULTI_FIELD_UPDATE"]
allowed_tools: ["evaluate_dependencies", "recalculate_price"]
---

# field-dependency

## Instructions
- Kiểm tra đồ thị phụ thuộc thực tế sau mỗi thay đổi; giữ nguyên trường phụ thuộc còn hợp lệ, chỉ báo trường bị ảnh hưởng.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `UPDATE, CHANGE_MIND, MULTI_FIELD_UPDATE` và thực thi bằng `evaluate_dependencies, recalculate_price`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
