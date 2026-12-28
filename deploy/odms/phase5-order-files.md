# P5-05 · Tệp đính kèm theo vòng xử lý

## Phạm vi

Chạy manifest `phase5_order_foundation.sql` trước khi bật `ODMS_ORDER_V2_FILES_ENABLED` (mặc định tắt). Cần bật Order V2 và các điều kiện đọc của WorkflowFeatures. Chế độ thử snapshot không cho phép tải tệp. Tắt cờ để ngừng API và job mới, giữ bảng và object. Không xóa dữ liệu bằng rollback schema.

Các liên kết ảnh trong draft và scope cũ vẫn do các dịch vụ hiện tại quản lý. Không sao chép hoặc đổi định danh của ảnh cũ. Tệp bổ sung không tự trở thành bằng chứng Mission. P5-06 và các handler khảo sát, bổ sung sẽ cấp mã vòng và mã mục cho giao diện.

## Tích hợp

- Trong giao dịch tạo vòng nghiệp vụ, gọi `OrderFiles.provision` với mã vòng, loại, khóa nguồn và bản đồ mã mục → bắt buộc. Không nhận danh sách quyền hay thông tin lưu trữ từ trình duyệt.
- DRAFT dùng draft đang hoạt động của Customer. SUPPLEMENT cần bật bổ sung, đúng Customer, yêu cầu INFORMATION và scope hiện hành. Manager phụ trách chỉ được xem sau khi chốt. SURVEY cần bật khảo sát, lịch và biên bản. Chỉ Manager phụ trách được xem, chỉ ghi khi khảo sát scope hiện hành.
- Gắn `OrderFileUploader` với round, item, required và onReadyChange. Khởi tạo mỗi mục ở trạng thái chưa sẵn sàng. Chỉ cho gửi khi mọi mục sẵn sàng. Dùng readOnly cho bản đã chốt, tháo component khi đổi tài khoản.
- Gọi `OrderFiles.seal` **trong cùng giao dịch, trước khi** chuyển bước hoặc thay đổi scope. DB từ chối thiếu mục bắt buộc hoặc còn tệp chưa READY. Giao dịch thất bại sẽ hoàn tác cả thao tác chốt.
- Chưa tự chuyển quyền từ draft sang Order sau khi gửi. P5-06 cần bàn giao tệp theo quyền của scope đã gửi trước khi đóng draft.

## Giao thức

Đường dẫn gốc là `/api/order-files/{round}/items/{item}`. Mọi thao tác đều yêu cầu đăng nhập. Chỉ nhận ID do nghiệp vụ cấp.

| Phương thức và đường dẫn tương đối | Tác dụng |
| --- | --- |
| GET | Danh sách tệp và các phần đã nhận |
| POST | Gửi filename, mime, size (byte) và sha256 dạng hex chữ thường. Cùng vòng, người tải và nội dung dùng lại ID cũ |
| POST /{id}/parts/{index} | Multipart trường file, đánh số từ 0, 512 KiB mỗi phần trừ phần cuối |
| POST /{id}/complete | Xác minh và lưu một lần. Gọi lại khi đã READY trả kết quả cũ |
| GET /{id} | Tải nội dung READY qua BE, không cache |
| DELETE /{id} | Gỡ một liên kết. Chỉ xếp lịch xóa object sau khi gỡ liên kết cuối |

Ảnh JPG/PNG tối đa 10 MiB và 24 triệu pixel. PDF/DOCX tối đa 20 MiB. Tối đa 10 tệp mỗi mục và 100 MiB mỗi vòng tính theo tệp duy nhất. Proxy và multipart cần cho phép một phần tải cộng header. Trình duyệt cần HTTPS hoặc localhost cho Web Crypto.

Hủy dừng truyền, chọn lại tệp để tiếp tục. Khi tệp sai nội dung, gỡ liên kết lỗi trước khi chọn lại. Lúc 03:25 giờ Việt Nam, job xét tối đa 25 phiên tải dở hết hạn, bỏ qua phiên đang xác minh còn hạn. Cần bật files, lifecycle, retention và có chính sách Admin đã duyệt. Tệp READY dùng khóa riêng dưới `orders/files/` và cơ chế đặt trước của ObjectCleanupOutbox. Không cấu hình thông báo S3 của Mission cho prefix này.

## Kiểm thử

`deploy/odms/verify_phase5.py` chạy CheckOrderWorkflow với dữ liệu tổng hợp trong giao dịch rollback. Storage và hàng đợi dọn object được giả lập. Các bài kiểm thử trực tiếp là OrderFilesTest và OrderFileUploader.test.tsx.
