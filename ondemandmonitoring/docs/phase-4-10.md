# P4-10 · Ảnh tham khảo của Customer

## Sử dụng

Mở nháp V3 đã nâng cấp, chọn đối tượng trong **Ảnh tham khảo**, tải ảnh hoặc chọn lại từ thư viện. Một ảnh có thể gắn với nhiều nguồn checklist, vị trí và yêu cầu riêng. Chọn mục đích nhận diện, minh họa vấn đề, kết quả mong muốn, tình trạng trước hoặc khác cho từng liên kết. Ghim và ghi chú dùng một lần chạm. Vùng chữ nhật và mũi tên dùng hai điểm. Hoàn tác bỏ điểm đang vẽ hoặc đánh dấu cuối.

Chú thích thuộc ảnh, dùng chung giữa các liên kết. Thay ảnh tạo ID mới và không giữ chú thích. Không sửa ảnh gốc đã lưu ở bước đối tượng hoặc dịch vụ. Gỡ liên kết cuối hủy liên kết V3 nhưng vẫn tôn trọng các nguồn khác, lịch sử và bản khôi phục.

## API và lưu trữ

BE trả `photoSchema=1` ở API nháp checklist. Lệnh preview và lưu dùng `photos`. Bỏ trường này giữ ảnh của nháp. Mảng rỗng gỡ mọi liên kết ảnh riêng của bước checklist. Trong JSONB, `checklistPhotos` giữ fileId, links và marks. `photoFileIds` là tập ID duy nhất BE tính từ tất cả các bước. Liên kết công việc dùng applicationId và code để giữ nguồn khi gộp hoặc tách.

Trình duyệt nhận JPEG, PNG và WebP, kiểm tra trần 40 MP cho ảnh V3 và chuẩn hóa hướng trước khi gửi JPEG tối đa 2560 px. BE giải mã, mã hóa lại và kiểm tra kích thước. Đọc ảnh riêng tư qua endpoint kiểm tra chủ nháp và đối chiếu hash. Khóa thuộc staging/orders, không tạo bản ghi media Mission. Tọa độ chú thích nằm trong [0,1]. Giới hạn 10 đánh dấu mỗi tệp, 3 ảnh mỗi công việc, vị trí hoặc yêu cầu, 5 ảnh mỗi đối tượng, 30 ảnh và 100 MiB mỗi đơn hoặc thấp hơn theo cấu hình. Cho phép một tệp thay thế tạm trong lúc chuyển liên kết.

File UPLOADED chưa gắn hoặc DETACHED được xử lý bởi DraftReferenceCleanup sau 24 giờ nếu không có ghim. Lưu nháp ghim các tệp cũ trước khi chuyển trạng thái trong cùng giao dịch. Không xóa S3 trực tiếp khi gỡ ảnh.

## Kiểm thử và migration

Chạy add_reference_annotations.sql sau add_monitoring_pois.sql, sau đó verify_reference_annotations.sql. ObjectCatalogSchema dùng cờ catalog checklist hiện có. Bảng order_poi_reference_links và order_reference_annotations phục vụ snapshot P4-13. Không tạo revision Order khi sửa nháp. Test OrderDraftPostgresTest dùng PostGIS trên bản sao và IMediaObjectStorage giả lập. Test FE dùng PhotoPanel.test.tsx và ReferencePhotos.test.tsx.
