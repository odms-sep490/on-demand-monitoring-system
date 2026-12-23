# ODMS trên ARM64

Quy trình tự động cho nhánh `main` được mô tả trong [GitHub Actions và GHCR](ACTIONS.md). Chỉ bật sau khi kiểm tra quyền truy cập hai image và bản dự phòng đang chạy.

Bản demo ngày 15/12/2026 dùng BE d596a45d, FE 8f41d075. Thư mục trên máy secondary là `/home/duc/odms/release-1215`. Domain là https://odms.duckdns.org.

## Kiểm tra bản đang chạy

```sh
cd /home/duc/odms/release-1215
docker compose -p odms config --quiet
docker compose -p odms ps
curl -fsS -o /main/null -w '%{http_code}\n' https://odms.duckdns.org/api/auth/csrf
docker compose -p odms exec -T db psql -U postgres -d odms -X -v ON_ERROR_STOP=1 < verify_current_schema.sql
```

Lệnh kiểm tra schema chỉ đọc. Dữ liệu nằm trong volume `odms_data`. Không dùng `down -v`, thao tác dọn Docker toàn máy hoặc đổi tên project khi cập nhật. Chỉ cập nhật service cần đổi bằng `docker compose -p odms up -d --no-deps --no-build --pull never api` hoặc thay `api` bằng `web` sau khi chuẩn bị đúng image và tệp. Kiểm tra lại health và HTTPS sau mỗi lần cập nhật.

## Cấu hình

- Host Nginx chỉ dùng `/etc/nginx/sites-available/odms.duckdns.org`, liên kết `sites-enabled/zz-odms.duckdns.org`. Bản cấu hình đang dùng nằm ở `odms.nginx.conf`. Giữ nguyên webroot ACME và liên kết của các nhóm khác.
- FE phục vụ Vite dist từ `web/` trên 127.0.0.1:18083. Build với `VITE_API_BASE_URL=https://odms.duckdns.org`, `VITE_USE_MOCK_API=false`, `VITE_COGNITO_REDIRECT_SIGN_IN=https://odms.duckdns.org/social/callback`, `VITE_FLIGHT_CONTROL_API_URL=https://odms.duckdns.org/flight-control` và cấu hình Cognito công khai của FE.
- BE Java 21 dùng JAR Maven đặt tại `api/app.jar`, chỉ lắng nghe qua 127.0.0.1:18082 trên host. Đặt tag phiên bản mới trong Compose khi thay image. Các image được build bằng `docker compose -p odms build db api` trên ARM64. Không đưa tệp bí mật vào build context.
- `runtime.properties` trên server thuộc root, nhóm 10001, quyền 0640, mount chỉ đọc thành /app/.env. Chứa cấu hình Spring, MyBatis, Cognito, S3, AI, VNPay sandbox và thông tin xác thực riêng. `pg_admin` là tệp mật khẩu riêng cho PostgreSQL. Không đưa hai tệp này vào Git. Tách prefix S3 theo môi trường và không tiêu thụ hàng đợi SQS local.
- Chỉ triển khai DB, BE và FE. Dịch vụ điều khiển bay, nhận dạng giọng nói và worker phân tích ảnh không nằm trong Compose. Route /flight-control/ trả 503 cho đến khi có dịch vụ.

## Khởi tạo DB mới

Phần này chỉ dành cho volume trống. Không chạy lại trên DB đã khởi tạo. Lấy hai tệp SQL từ `ondemandmonitoring/src/main/resources/seeddata/migrations/` đúng phiên bản backend. Cần tạo mật khẩu ngẫu nhiên riêng cho postgres và odms_app trước lần đầu.

1. Khởi động riêng db và chờ healthy. Chạy init.sql bằng postgres trên database odms, truyền biến psql app_password trùng SPRING_DATASOURCE_PASSWORD trong runtime.properties qua stdin bảo mật.
2. Chạy một container api tạm với JPA_DDL_AUTO=update, không publish cổng. Chờ khởi tạo xong danh mục và tài khoản seed, sau đó dừng container tạm.
3. Chạy bootstrap_after_hibernate.sql trên database odms với ON_ERROR_STOP=1. Nếu chạy bằng postgres, chuyển quyền sở hữu bảng public.resource_reservation_mutex cho odms_app. Chạy verify_current_schema.sql thành công trước khi phục vụ lưu lượng.
4. Khởi động api và web bằng Compose. Giá trị bình thường của JPA_DDL_AUTO là validate. Kiểm tra login bằng tài khoản đã có trong Cognito.
