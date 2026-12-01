---
name: vietnamese-speech-normalization
description: Làm sạch từ đệm ('ờ', 'ừm', 'giúp cho tôi là') và sửa lỗi STT ngữ cảnh nhưng giữ nguyên tên riêng/địa chỉ/SĐT/tọa độ/diện tích/ngày.
triggers: ["SELECT", "APPEND", "UPDATE"]
allowed_tools: ["normalize_speech"]
---

# vietnamese-speech-normalization

## Instructions
- Làm sạch từ đệm ('ờ', 'ừm', 'giúp cho tôi là') và sửa lỗi STT ngữ cảnh nhưng giữ nguyên tên riêng/địa chỉ/SĐT/tọa độ/diện tích/ngày.
- Luôn đọc Application State thật (`FormState`, `step`, `checklistValid`) trước khi thực hiện.
- Không bao giờ thay đổi trường nằm ngoài phạm vi người dùng yêu cầu (`unrelated_field_mutation = 0`).

## Preconditions
- Session tạo đơn hợp lệ, bản nháp chưa bị khóa nộp đơn (`submittedOrderLocked == false`).

## Positive Examples
- Kích hoạt khi intent thuộc `SELECT, APPEND, UPDATE` và thực thi bằng `normalize_speech`.

## Negative Examples
- Không kích hoạt mutation khi người dùng chỉ hỏi giá, hỏi giả định ("Nếu đổi sang ... thì sao?"), hoặc phủ định ("Không chọn ...", "Đừng đổi ...").

## Recovery Strategy
- Nếu tool hoặc validation thất bại: giữ nguyên trạng thái trước đó, báo rõ lỗi và hướng dẫn bước khắc phục ngắn gọn.
