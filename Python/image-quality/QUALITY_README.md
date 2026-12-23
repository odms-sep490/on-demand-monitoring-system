# Kiểm tra chất lượng ảnh phục vụ gợi ý bàn giao

Trong màn hình nghiệm thu, bấm **Lấy gợi ý ảnh từ AI** để kiểm tra ảnh đủ điều kiện của checklist đang chọn. Kết quả hiện hành được tái sử dụng, job đang chạy được dùng chung. Kết quả tự cập nhật qua realtime; không tự chọn ảnh, duyệt checklist hoặc công bố cho khách hàng. Không khôi phục UI kiểm tra chất lượng cũ.

## WSL (Ubuntu)

Từ thư mục gốc của dự án, đặt `IMAGE_QUALITY_INTERNAL_TOKEN` trong tệp `.env` trước khi chạy. Chỉ cần tạo môi trường và cài thư viện lần đầu.

```bash
python3 -m venv .ai-runtime/image-quality/venv
.ai-runtime/image-quality/venv/bin/python -m pip install -r Python/image-quality/requirements-quality.txt
bash scripts/wsl-image-quality.sh "$PWD"
```

## Chạy worker

Cần Python 3.10+ và cài `pip install -r requirements-quality.txt` trong môi trường riêng.

Cấu hình BE và worker bằng cùng secret `IMAGE_QUALITY_INTERNAL_TOKEN` (không commit). BE cần:

- `IMAGE_QUALITY_ENABLED=true`
- `IMAGE_QUALITY_WORKER_URL=http://localhost:8000`
- `IMAGE_QUALITY_INTERNAL_TOKEN` khớp worker

Tại thư mục này, chạy `python -m uvicorn quality_service:app --host 127.0.0.1 --port 8000` với biến môi trường secret đã thiết lập. Restart BE bằng cấu hình DB hiện có; không đổi `ddl-auto` sang `create`. Các bảng chất lượng được khởi tạo bổ sung bởi `ImageQualitySchemaInitializer`.

Có thể build `docker build -f Dockerfile.quality -t odms-image-quality .` và chạy container với secret qua `--env-file`, cổng chỉ bind `127.0.0.1:8000`.

## Phạm vi và giới hạn

Dùng lại bộ đo OpenCV/Pillow trước đây: đọc JPEG/PNG, đối chiếu checksum/MIME, độ nét, độ sáng, kích thước và dHash. Gợi ý dùng profile PANORAMA: cạnh dài tối thiểu 1280 px, cạnh ngắn 720 px. Đây là ngưỡng kỹ thuật tham khảo; không xác nhận nội dung ảnh đáp ứng hợp đồng. Không có classifier AI chất lượng đã được hiệu chỉnh.

Ảnh mờ, thiếu sáng hoặc thiếu kích thước cần xem lại; lỗi worker không được coi là đạt. Quyết định thủ công đã có không bị ghi đè. Không đổi trạng thái media, thanh toán, nhiệm vụ hay quyền bàn giao.

Job giữ lịch sử và có lease; lỗi mạng retry tối đa 3 lần. Lấy gợi ý lại để thử lại job đã thất bại. GET chỉ đọc; POST mới khởi tạo kiểm tra. Mỗi người có giới hạn hàng đợi và tần suất như bộ kiểm tra trước đây.

## Kiểm thử và tắt

Chạy `python -m unittest test_quality -v`. BE: `mvnw.cmd test -Dtest=ImageQualityServiceTest,ImageQualityRealtimeTest,ChecklistDeliverySuggestionServiceTest,ChecklistDeliverySuggestionPolicyTest`.

Đặt `IMAGE_QUALITY_ENABLED=false` để tắt xử lý nền, giữ lịch sử phục vụ đối chiếu. Không tự xóa bảng hoặc tệp gốc.
