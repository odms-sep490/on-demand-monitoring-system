# P4-17 · Rà soát checklist theo đối tượng

Máy Windows, Ryzen 7 5800H, 16 luồng, RAM 16 GiB, Java 21.0.12, PostgreSQL/PostGIS trong Docker. Các phép đo cục bộ dưới đây tách riêng từng tầng. Thời gian tính bằng ms.

## Hồi quy và dữ liệu

- Maven chạy 136 test liên quan, 0 lỗi, 0 bỏ qua. Chạy lại 2 test OrderDraftPostgresTest sau khi bổ sung đo lưu và Manager, cả hai đạt. Phạm vi gồm quyền truy cập chéo bản nháp, xem trước, lịch sử, giới hạn, quy tắc, phiên bản, bằng chứng, giữ tham chiếu tệp và dọn dữ liệu thử.
- Vitest đạt 179/179 trong 30 file. Kiểm tra hủy phản hồi cũ, đổi phiên nháp, lỗi lưu, phản hồi thiếu trường, tương thích hợp đồng dữ liệu và thao tác bàn phím. jsdom cảnh báo thiếu getComputedStyle cho phần tử giả nên kiểm tra bố cục riêng trên Chrome.
- Dùng pg_dump chỉ đọc và DB thử riêng. Bản sao sau migration có 13 Order, 25 dòng order_checklist_items, 0 khóa ngoại chưa xác thực. Số dòng và checksum nội dung của 187 bảng demo trước/sau giống nhau, loại trừ spatial_ref_sys. Đã dừng container tự xóa.
- Cache chỉ chứa quy tắc đã công bố, tối đa 32 khóa, 10 phút, phân theo tập profile và phiên bản công bố. Đọc lại khi làm mới hoặc ghi có khóa. Không lưu kết quả hay nội dung nháp vào cache chung. Nhật ký benchmark chỉ ghi số đo tổng hợp.

## Spring và DB

Bật ODMS_CHECKLIST_LOAD=isolated trên môi trường kiểm thử cô lập. Gọi trực tiếp controller/service, 20 mẫu mỗi dòng, mỗi đối tượng có một lượt dịch vụ và một công việc. Bảng dùng lần chạy bổ sung. Lần đầu của bộ 20 đối tượng dùng lại cấu hình của bộ 1.

| Luồng | Lần đầu | P95 | Số câu SQL mỗi lần đo ổn định |
|---|---:|---:|---:|
| Preview 1, phản hồi 4.279 byte | 152,99 (9 SQL) | 44,43 | 8 |
| Preview 20, phản hồi 67.372 byte | 55,07 (8 SQL) | 55,09 | 8 |
| Lưu sửa 1 | — | 59,11 | 21 |
| Lưu sửa 20 | — | 101,17 | 21 |
| Manager xem xét và kiểm tra sẵn sàng, revision 1 | — | 106,08 | 15 |
| Cùng phạm vi 2 đối tượng, 4 mục tiêu, revision 2 | — | 105,20 | 21 |

## Bộ tính checklist

ChecklistLoadTest dùng 20 lượt mỗi luồng, tổng 3.600 lượt, 0 lỗi. Heap JVM quan sát 88–270 MiB. Ảnh chỉ là tham chiếu. Mỗi ô là P95 theo số luồng. JVM nóng dần, không suy ra chi phí từng POI bằng cách trừ hai dòng.

| Đối tượng / lượt dịch vụ / việc / POI / ảnh | 1 | 5 | 10 | 20 |
|---|---:|---:|---:|---:|
| 1/1/5/2/1 | 1,01 | 0,71 | 1,47 | 2,91 |
| 5/12/35/15/8 | 2,11 | 2,63 | 3,83 | 6,97 |
| 12/30/90/60/20 | 2,39 | 3,74 | 7,94 | 24,84 |
| 20/50/150/100/30 | 4,63 | 7,86 | 15,38 | 31,73 |
| 20/50/150/250/30 | 2,19 | 4,55 | 6,87 | 24,91 |

## Lịch sử và migration

Trong src/main/resources/seeddata/migrations, chạy index_checklist_sources.sql sau add_checklist_snapshots.sql ngoài transaction. Đã thử áp dụng hai lần, gỡ bằng `DROP INDEX CONCURRENTLY public.checklist_sources_by_item` và áp dụng lại thành công trên bản sao.

verify_checklist_load.sql yêu cầu DB thử có tên phù hợp và odms.isolated_test=on. Script tạo 45.000 dòng tạm, loại bản sao index mới khỏi phép đo gốc, chạy EXPLAIN ANALYZE rồi rollback. Với 150 lần tra cứu, index cũ trả 450 dòng ứng viên mỗi lần, index mới trả 3. Hai lượt trước là 188,497 và 49,386 ms, sau là 1,777 và 2,172 ms. Đây là truy vấn con lịch sử.

## Chrome và giới hạn

Chạy node e2e/phase4/matrix.mjs trong repo FE. 20 đối tượng, 150 việc, 20 mẫu mỗi thao tác, đo tới hai khung hình kế tiếp. Cả bốn cấu hình đạt kiểm tra tràn ngang và bàn phím.

| Khung nhìn | Checkbox | Đổi đối tượng | Mở ngăn chi tiết |
|---|---:|---:|---:|
| 1360×840 VI | 22 | 29 | 33 |
| 1360×840 EN | 24 | 30 | 34 |
| 390×840 VI | 21 | 30 | 31 |
| 390×840 EN | 18 | 28 | 28 |

Các mẫu đã đo nằm trong mục tiêu tương ứng. Chrome thu hẹp cửa sổ chỉ mô phỏng chiều rộng điện thoại. Chưa đo hết hoạt ảnh, tải HTTP đa người dùng, danh sách và Order sát trần xuyên suốt, S3 thật, hoặc chạy cặp image cũ/mới. P4-18 cần kiểm tra toàn bộ suite, build, E2E theo vai trò và bản BE dự phòng trước quyết định mở cờ.
