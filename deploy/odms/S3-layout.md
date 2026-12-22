# Chuyển đổi S3 của ODMS

## Phạm vi và cấu hình

Giữ nguyên bucket, region, URL queue, thông tin xác thực và giá trị AWS_S3_PREFIX cũ.
Mặc định ghi V1. Cả hai chế độ đọc các khóa đã lưu trong DB và kiểm tra định danh
V1/V2 khi xác thực, sao chép hoặc dọn ảnh. Không đổi tên hàng loạt và không cần SQL migration.

| Môi trường | AWS_S3_BUCKET | AWS_S3_PREFIX cũ |
|---|---|---|
| Dev | odms-monitoring-media-dev | drone-media |
| Production | odms-monitoring-media | odms-server-demo |

Các biến sau là giá trị mặc định. Dùng cùng giá trị trên mọi bản chạy đọc chung dữ liệu.

```dotenv
AWS_S3_LAYOUT_VERSION=V1
AWS_S3_ROOT_PREFIX=
AWS_S3_MEDIA_PREFIX=drone-media
AWS_S3_ORDER_PREFIX=orders
AWS_S3_CONTRACT_PREFIX=contracts
```

Chỉ đổi AWS_S3_LAYOUT_VERSION thành V2 sau khi kiểm tra quyền và notification.
Giữ nguyên các tên prefix đã dùng sau khi phát sinh dữ liệu. Việc đổi tên tùy ý
có thể khiến kiểm tra đường dẫn tệp cũ không còn khớp.

| Loại tệp | V1 (P là AWS_S3_PREFIX) | V2 |
|---|---|---|
| Mission | P/{staging/missions,missions,final,derived}/ | drone-media/{staging/missions,missions,final,derived}/ |
| Ảnh Order tạm | P/staging/orders/ | orders/staging/drafts/ |
| Ảnh đã chuyển vào Order | P/orders/ | orders/references/ |
| Tài liệu | P/orders/files/ | orders/files/ |
| Hợp đồng và mẫu | order-contracts/{orders,templates}/ | contracts/{orders,templates}/ |
| Hình minh họa | service-illustrations/, device-illustrations/ | services/illustrations/, devices/illustrations/ |
| Bảo trì | maintenance-evidence/ | devices/maintenance/ |
| Hoàn tiền | P/refund-receipts/ | payments/refund-receipts/ |
| Báo cáo | P/inspection-reports/ | reports/inspections/ |
| Ảnh thử thiết bị | P/diagnostics/media-probes/ mặc định | diagnostics/media-probes/ |

## Kiểm tra trước phát hành

1. Dùng AWS CLI với tài khoản vận hành được phép đọc cấu hình. Chạy
   `python deploy/odms/check_s3_layout.py --owner <account-id>`. Lệnh chỉ đọc.
   Hai rule ObjectCreated ở Dev theo dõi drone-media/missions/ và drone-media/staging/missions/.
   Production có thêm hai rule tương ứng dưới odms-server-demo/. Giữ chúng cho phiên upload cũ.
   Duy trì cả bốn rule trong thời gian còn có khả năng rollback. Mọi đích phải trỏ đúng
   queue odms-flow4-media-events (Dev có hậu tố -dev). Không dùng rule drone-media/ bao trùm.
2. Dùng IAM simulator kiểm tra từng prefix. Tệp s3-dev-v2-policy.json là phần bổ sung
   dự kiến cho Dev. Chỉ áp dụng sau khi được duyệt. Không thay thế policy hiện hữu.
   Kiểm tra riêng quyền AbortMultipartUpload cho media. Kiểm tra GetObject, PutObject
   và DeleteObject theo phạm vi cần thiết. Xác nhận Dev không truy cập bucket Production và ngược lại.
3. Chạy CI từ bản sao không có .env bằng `python deploy/odms/verify.py`.
   Chạy thêm test FE upload, download và hợp đồng. Dùng bản sao DB có tệp mẫu,
   vô hiệu hóa tác vụ bên ngoài và các job không liên quan.
4. Môi trường E2E riêng dùng V2, bucket Dev, AWS_S3_ROOT_PREFIX=e2e/<run-id>
   với run-id chỉ gồm chữ, số, dấu gạch dưới hoặc gạch ngang. Đặt MEDIA_SQS_ENABLED=false.
   Không dùng DB thật. Mỗi lần chạy cần ID riêng. Dùng SQS mô phỏng cho thử retry/DLQ.
5. Kiểm tra tạo, đọc lại và so sánh SHA-256 cho từng tệp. Kiểm tra ảnh gốc, thumbnail,
   preview, hợp đồng, tệp đính kèm, tham chiếu và biên lai. Chỉ gỡ tệp do chính lần chạy tạo ra.
   Đối chiếu object_cleanup_outbox với S3. Không chạy dọn theo toàn bucket.
6. Phát hành BE tương thích với V1 trước. Thử V2 ở Dev trước khi đổi cấu hình Production.
   Khi phát hành theo quy trình dự án, dùng PR feature vào dev, kiểm tra CI rồi PR dev vào main.
   Giữ image đã kiểm thử và bản cấu hình trước thay đổi. Không cần đổi API hoặc build lại FE cho prefix.

## Rollback

Khi xuất hiện lỗi đọc, 403, upload bị treo hoặc cleanup bất thường, tạm dừng tác vụ
dọn liên quan và đặt AWS_S3_LAYOUT_VERSION=V1 trên BE có hỗ trợ cả hai phiên bản.
Giữ bucket và các prefix cũ, khởi động lại riêng BE. Kiểm tra tệp V1, tệp V2 và
phiên multipart đang mở. Không hạ xuống image chưa hỗ trợ V2 khi DB đã chứa khóa V2.

Khôi phục notification chỉ khi cần. So sánh cấu hình hiện hành với bản đã áp dụng,
dừng nếu có thay đổi của người khác. Không gỡ rule đang nhận sự kiện cho upload còn mở.
Trong AWS CloudShell, sau khi kiểm tra đúng bucket và tài khoản, dùng bản sao JSON
tương ứng và đọc lại toàn bộ cấu hình.

```sh
aws s3api put-bucket-notification-configuration --bucket "$bucket" --expected-bucket-owner "$owner" --notification-configuration "file://$backup"
aws s3api get-bucket-notification-configuration --bucket "$bucket" --expected-bucket-owner "$owner"
```
