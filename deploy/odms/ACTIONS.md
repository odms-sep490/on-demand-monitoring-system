# Triển khai ODMS từ nhánh main

Bộ tệp này không tự cài lên server. Việc đẩy workflow lên GitHub sẽ bắt đầu build khi có push vào `main`. Server chỉ nhận bản mới sau khi cài và bật timer riêng.

| Repo thuộc odms-sep490 | Workflow | Image |
| --- | --- | --- |
| on-demand-monitoring-system | .github/workflows/odms-api.yml | ghcr.io/odms-sep490/odms-api |
| ondemand-monitoring-web | .github/workflows/ci.yml | ghcr.io/odms-sep490/odms-web |

## Trước khi bật

1. Kiểm tra quyền ghi nhánh `main` và quyền sửa workflow. Người được phép cập nhật nhánh hoặc ghi vào package có thể đưa code lên máy demo. Nên giới hạn quyền ghi package cho đúng repo và dùng review cho nhánh triển khai.
2. Trong repo FE, tạo hai Actions **Variables** `VITE_AWS_COGNITO_DOMAIN` và `VITE_AWS_COGNITO_CLIENT_ID` từ cấu hình client hiện hành. Đây là thông tin công khai trong trình duyệt. Không dùng client secret, file .env hoặc thông tin đăng nhập DB. API và URL callback đã trỏ về domain demo.
3. Giữ bản sửa Admin Dashboard khi đưa BE lên main. Đảm bảo Dockerfile, test, workflow và thư mục triển khai cần thiết được Git theo dõi. Không đưa runtime.properties, pg_admin, tệp cấu hình Docker đăng nhập hoặc các bản sao DB vào Git.
4. Actions dùng GITHUB_TOKEN với packages:write để xuất bản. Sau lần build đầu cần kiểm tra hai package là **Private**, đúng repository và tài khoản đọc có quyền Read. Workflow không tự thay đổi visibility của package có sẵn. Mỗi bản đạt kiểm tra có tag SHA đầy đủ. Chỉ commit đầu nhánh mới được gắn tag main.
5. Xác nhận schema tương thích và có bản sao lưu trước khi chạy lần đầu. BE dùng validate, các initializer hiện tại vẫn có thể ghi dữ liệu khi khởi động. Tạm dừng rollout nếu cần migration hoặc nếu hai bản API và FE bắt buộc phải chạy cùng phiên bản.

## Kiểm tra local

Trên Linux hoặc WSL trong thư mục deploy/odms chạy `python3 -B test_update.py`. Bộ test giả lập Docker, lệnh kiểm tra HTTP và lỗi khôi phục. Dùng `docker compose -f compose.yaml config -q` để kiểm tra cấu hình gốc. Kiểm tra hai workflow bằng actionlint từ từng checkout.

BE chạy Maven verify với PostgreSQL tạm có PostGIS và pgvector. Các test phụ thuộc biến môi trường khác giữ điều kiện chạy của dự án. Không trỏ test vào DB demo. Frontend chạy Web CI trước khi build image. Runner phát hành dùng Linux ARM64. Context Docker chỉ gồm Dockerfile và JAR hoặc dist.

## Cài sau khi có phê duyệt triển khai

Chép riêng ba tệp update.py, odms-update.service và odms-update.timer vào thư mục release hiện tại. Không ghi đè compose.yaml hoặc thay cấu hình đang hoạt động. Cần Docker Compose hỗ trợ !override, Linux có Python 3, curl, systemd và user duc đã có quyền Docker. Giữ web/, web.conf, image cũ, runtime.properties và pg_admin. Không chạy các lệnh này khi chỉ kiểm thử local.

```bash
cd /home/duc/odms/release-1215
docker compose -p odms ps
test ! -e compose.override.yaml
mkdir -p -m 700 ../ghcr
docker --config ../ghcr login ghcr.io -u YOUR_GITHUB_USERNAME
```

Nhập PAT classic có quyền read:packages khi Docker hỏi mật khẩu. Dùng tài khoản chỉ được đọc hai package cần thiết nếu có thể. Không truyền token trong dòng lệnh. Docker có thể lưu token dạng base64 nên phải giữ thư mục ghcr riêng tư. Nếu đã có override do người khác quản lý, dừng và kiểm tra trước. Kiểm tra hai image trước khi bật.

```bash
docker --config ../ghcr pull --platform linux/arm64 ghcr.io/odms-sep490/odms-api:main
docker --config ../ghcr pull --platform linux/arm64 ghcr.io/odms-sep490/odms-web:main
sudo install -m 0644 odms-update.service odms-update.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl start odms-update.service
docker compose -p odms ps
curl -fsS -o /main/null https://odms.duckdns.org/api/auth/csrf
curl -fsS -o /main/null https://odms.duckdns.org/
sudo systemctl enable --now odms-update.timer
systemctl list-timers odms-update.timer
```

## Vận hành

Mỗi 5 phút sau khi lượt trước kết thúc, timer kiểm tra cả hai tag. Script chỉ đổi service có digest mới trong project odms. Compose đọc compose.yaml cùng compose.override.yaml. File override cố định digest và bỏ mount web/ khi chuyển FE sang image, giữ nguyên web.conf. Dùng `docker compose -p odms` trong thư mục release để tự nạp override. Tránh lệnh chỉ định duy nhất -f compose.yaml sau khi đã chuyển sang GHCR.

Trong lúc thay container có thể gián đoạn ngắn. Nếu kiểm tra sức khỏe container hoặc HTTP nội bộ lỗi, script khôi phục image trước của riêng service lỗi. Nếu tiến trình dừng đột ngột, lần tiếp theo ưu tiên khôi phục. Digest lỗi bị chặn đến khi có bản khác hoặc quản trị viên kiểm tra rồi xóa đúng tệp .odms-rejected-api hoặc .odms-rejected-web. Lỗi tải image không thay thế container hiện tại. Hai service cập nhật độc lập. Không tự sửa schema, khôi phục dữ liệu DB hay dọn image toàn máy.

```bash
cd /home/duc/odms/release-1215
journalctl -u odms-update.service -n 60 --no-pager
touch .odms-paused
# Nếu cần khôi phục một service đã từng cập nhật thành công
python3 update.py rollback api
# Hoặc dùng python3 update.py rollback web cho FE
docker compose -p odms ps
# Khi đã có bản sửa và muốn cho phép cập nhật tiếp
rm -- .odms-paused
```

Theo dõi dung lượng image của ODMS, giữ image hiện tại và bản dự phòng. Không chạy docker system prune, compose down -v, hoặc reload Nginx dùng chung.

Tham khảo [GHCR](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-container-registry) và [runner GitHub Actions](https://docs.github.com/en/actions/reference/runners/github-hosted-runners).
