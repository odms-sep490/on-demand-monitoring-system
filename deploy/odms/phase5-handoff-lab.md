# Phase 5 · Từ tạo đơn đến bàn giao phạm vi báo giá

## Môi trường và cách chạy lại

- Dùng PostgreSQL tạm tên `odms_lab_copy` trong mạng Docker riêng, khôi phục từ pg_dump, so sánh dữ liệu trước migration. Chạy `phase5_order_foundation.sql` trên bản sao. Không dùng DB demo làm đích của ứng dụng.
- Cấu hình như [lab tích hợp](phase5-live-lab.md) với Nginx tại `127.0.0.1:56304`, FE production build tắt mock API, BE Spring Boot Java 21 chạy amd64. Dùng issuer JWT nội bộ và nguồn kiểm tra vùng bay giả lập không có giao cắt. Chặn truy cập dịch vụ bên ngoài. Không kiểm thử Cognito, S3 hay nguồn vùng bay thực trong lượt này.
- Tạo riêng lab-ADMIN, lab-CUSTOMER có hồ sơ và lab-MANAGER với định danh tương ứng. Bật wizard đối tượng, dịch vụ, checklist và các bước V2 từ preflight, submit, phân công tới khảo sát, đề xuất, rework, xác nhận và readiness ở cả hai phía.
- Tại thời điểm chạy, cả 9 hồ sơ dịch vụ trên bản sao đều chưa kích hoạt và chưa có quy tắc checklist. Chỉ trên bản sao, bật AREA_MONITORING và tạo quy tắc GEN01 ở trạng thái PUBLISHED, RECOMMENDED, số ảnh tối thiểu 1, chuẩn 2, tối đa 4. Đây là dữ liệu kiểm thử. Khi triển khai cần Admin duyệt danh mục thực tế.
- Trên FE, đặt `ODMS_P5_LAB` tới thư mục chứa tệp JWT theo tên vai trò ADMIN, CUSTOMER, MANAGER. Đặt `ODMS_P5_TEMP_ONLY=odms_lab_copy` sau khi xác minh proxy chỉ tới lab. Chạy `node e2e/live/phase5-handoff.mjs` với Chromium hoặc đặt PW_CHROMIUM_PATH. Script cần lab đã chuẩn bị sẵn, lịch trống, dùng một lần trên bản sao mới. Để chạy liên tiếp, script đặt khoảng di chuyển bằng 0 trong lúc đặt lịch và khôi phục giá trị ban đầu trong finally. Phiên bản cấu hình có tăng trong lab.

## Kịch bản và kết quả

Lượt đầu chạy từng bước để chẩn đoán và sửa lỗi. Lượt sau chạy script xuyên suốt. Playwright thực hiện gửi đơn, kiểm tra sơ bộ, phản hồi cuối, xác nhận và khóa phạm vi. Các bước tạo nháp, lịch hẹn, biên bản và đề xuất kết hợp API thật của từng vai trò.

1. Customer tạo đơn một tòa nhà, yêu cầu tư vấn đầu ra, chọn checklist hai ảnh và gửi. Manager tiếp nhận, kiểm tra khu vực, yêu cầu khảo sát. Customer xác nhận lịch. Manager khởi hành, bắt đầu, hoàn thành khảo sát và chốt biên bản.
2. Readiness còn chặn SERVICE. Manager đề xuất đầu ra. Customer đồng ý, mở bản sửa, chọn ảnh, rà checklist và gửi lại cùng đơn. Kiểm tra lịch bận trong thời gian di chuyển và thực hiện khảo sát lần hai.
3. Customer yêu cầu ưu tiên mặt trước. Manager gửi phương án thứ ba. Trước xác nhận vẫn còn chặn CONSENT. Customer đồng ý, xác nhận phạm vi. Manager kiểm tra và chốt khi danh sách chặn trống.

| Đơn lab | Giai đoạn | Phiên bản workflow | Công việc | Ảnh | Video |
|---|---|---:|---:|---:|---:|
| ORD-20261221-588676 | READY_FOR_QUOTATION | 22 | 1 | 2 | 0 |
| ORD-20261221-92CE7E | READY_FOR_QUOTATION | 22 | 1 | 2 | 0 |

Đối chiếu SQL cho thấy mỗi đơn có đúng một biên nhận trỏ tới phạm vi hiện hành và chứa yêu cầu ưu tiên mặt trước. Trạng thái Order vẫn là UNDER_REVIEW. Kiểm tra riêng bằng QuoteReadiness.handoff trong giao dịch rollback với quyền Manager đã đọc được cả hai bản đúng và trả CONCURRENT_UPDATE khi đổi chéo hai biên nhận. Hàm cần khóa dòng nên không dùng transaction read-only.

Điểm dừng là bàn giao dữ liệu cho báo giá. Chưa tính giá, phát hành báo giá hay kiểm thử hợp đồng và thanh toán trong kịch bản này.
