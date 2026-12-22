# P5-06 · Customer rà soát trước gửi

## Bật thử

Chỉ dùng trên DB tách biệt đã áp dụng `phase5_order_foundation.sql`. Cần có wizard đối tượng, đọc và lưu nháp dịch vụ, checklist V3 và Order V2. Tắt chế độ snapshot sandbox. Bật thêm các cờ sau trong môi trường thử.

```dotenv
ODMS_ORDER_V2_FILES_ENABLED=true
ODMS_ORDER_V2_PREFLIGHT_ENABLED=true
VITE_ORDER_V2_PREFLIGHT_ENABLED=true
```

Cờ VITE được đọc khi build FE. Mặc định các cờ mới tắt. Khi tắt, giữ nguyên bảng, liên kết và object. Chức năng gửi chính thức vẫn tắt.

## Hợp đồng API

Customer mở một nháp mới thuộc tài khoản của mình, còn hạn, schema 3, bước CHECKLISTS_READY. Không dùng cho đơn đã phát hành hoặc nháp sửa Order.

1. POST `/api/order-drafts/{id}/preflight/open?version=6` mở lại bản rà soát hoặc tạo một vòng DRAFT cùng mục tài liệu qua P5-05. Kết quả có thông tin liên hệ, lịch, phiên bản chính sách, ba cam kết và revision. Không tự đánh dấu đồng ý khi mở lại.
2. POST `/api/order-drafts/{id}/preflight/preview` với version, revision, details, policy, accepted và warningToken. Mỗi lần lưu thành công kể cả khi còn lỗi nhập liệu sẽ tăng revision. Xung đột phiên bản cần tải lại. Không gửi lại lệnh ghi tự động.
3. Kiểm tra errors để chuyển tới trường cần sửa. Nếu warnings có phần tử, chỉ gửi lại warningToken khi Customer chủ động xác nhận. Cảnh báo trùng chỉ xét Order của chính Customer còn hiệu lực, có ngày dự kiến giao nhau và khu vực giao nhau. Đơn định kỳ không bị loại tự động.
4. Khi ready là true, hệ thống chỉ ghi bản rà soát, nội dung chính sách, thời điểm và dấu xác nhận. Không tạo Order, không khóa vòng và không gửi thông báo.

## Các lựa chọn cần duyệt trước khi mở gửi

- Ngày đầu và cuối theo giờ Việt Nam, cho phép cùng ngày. Lịch linh hoạt cần số giờ báo trước không âm. Định kỳ là ý định của khách, chưa sinh lịch tự động.
- Chủ sở hữu có thể đính kèm hồ sơ. Người được ủy quyền cần ít nhất một tệp READY. Chưa rõ quyền tiếp cận cần tư vấn và xác nhận cảnh báo. Tệp READY chỉ cho biết hệ thống đã kiểm tra định dạng và nội dung kỹ thuật.
- Nội dung hai ngôn ngữ là bản dự thảo trong OrderPreflight.TERMS. Mã chính sách có dấu băm nội dung. Cần duyệt nguyên văn trước khi chốt bản dịch.

## Ranh giới P5-07

Không dùng riêng confirmed_at làm điều kiện gửi. Cần khóa và kiểm tra lại chủ sở hữu, version, revision, policy, phạm vi, ngày, cảnh báo và tập tệp hiện hành trong giao dịch gửi. Gắn lại bằng chứng và khóa vòng trước khi đóng nháp. Thay đổi liên kết tệp làm mất hiệu lực xác nhận cũ. Phiên bản nháp khác có vòng riêng.
