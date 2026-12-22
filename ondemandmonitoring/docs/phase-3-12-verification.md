# P3-12 · Nghiệm thu dịch vụ theo đối tượng

Ngày 19/12/2026, máy Windows, Ryzen 7 5800H, RAM 16 GB, PostgreSQL/PostGIS trong Docker. Các bộ kiểm thử Java và Vitest chạy đồng thời. Kết quả phục vụ kiểm tra tích hợp nội bộ.

**Giữ tắt gửi đơn mới.** Chưa có căn cứ bật `submit-enabled` hoặc dùng image GHCR cũ để rollback. Bản sao nâng cấp có 9 định nghĩa, 6 ứng viên, 2 liên kết với danh mục và 0 ứng viên hoạt động. Bốn liên kết bổ sung chỉ là dữ liệu thử sao chép từ AREA_MONITORING. Cần hoàn tất nội dung dịch vụ, checklist, sản phẩm bàn giao và xác minh image dự phòng trước khi mở ghi thật.

## Kết quả mới nhất

| Bộ kiểm tra | Kết quả |
|---|---|
| BE toàn bộ | Maven clean verify qua deploy/odms/verify.py đạt 3.029/3.029, 0 bỏ qua. Kiểm tra báo cáo bắt buộc đạt. Phần đo bổ sung cho bulk và khôi phục được chạy sau khi lấy mã cho lượt toàn bộ, có trong bộ 62 ca trên bản sao |
| Test trên các bản sao | 62/62, gồm 38 ca PostgreSQL, 23 ca quy tắc và 1 ca rollback. Harness tích hợp trình duyệt đạt riêng trên hai bản sao |
| Vitest mặc định | 3.545/3.545 trên 469 tệp, 0 bỏ qua. Chạy lại riêng tệp MissionDetailPage đạt 26/26 |
| FE | ESLint, TypeScript, Vite build đạt. Playwright mô phỏng 8/8 và tích hợp 8/8 tổ hợp Manager |
| DB | Cả hai bản sao qua verify_phase3.sql và verify_phase3_copy.sql. Chạy lại migration giữ nguyên checksum 5 nhóm P3 |

Ca thời tiết trước đây có lúc không quan sát được lệnh bắt đầu mission khi chạy tổng. Test mới điều khiển rõ lúc hoàn tất phản hồi xác nhận, kiểm tra nút bắt đầu chưa xuất hiện trong lúc chờ, đợi nút có thể thao tác và xác nhận đúng một lần gọi. Không tăng timeout hoặc thay đổi xử lý thời tiết.

## Kiểm tra bổ sung

- T01. Chạy M05b trên hai bản sao, đối chiếu F01 và F04 bằng SQL chỉ đọc. Bốn mã thiếu liên kết thật là CONSTRUCTION_PROGRESS, EXTERIOR_INSPECTION, ROOF_INSPECTION và LANDSCAPE_MONITORING. Các mã này cần nội dung được phê duyệt trước khi triển khai. Không sử dụng dữ liệu thử để seed môi trường thật.
- T02. Bộ hồi quy Admin kiểm tra quyền, preview, cập nhật đồng thời, giới hạn và tính nguyên tử. F04 dùng hàm API của FE để kích hoạt 6 hồ sơ trên bản sao.
- T03. F01 lưu và mở một nhà với một dịch vụ, ẩn chọn nhiều. F02 kiểm tra 3 dịch vụ của một nhà xưởng cùng gắn một checklist, giữ 3 nguồn dịch vụ trong manifest. Việc hợp nhất checklist do Phase 4 xử lý. F03 kiểm tra thêm, gỡ, thay thế, sao chép độc lập trên 3 tòa nhà. F04 mở bộ chọn thật với dữ liệu từ Spring trên Chrome. F05 thử yêu cầu riêng cần tư vấn. F06 tách yêu cầu kiểm tra pin của một nhà xưởng, giữ nguyên nội dung và ảnh chung ở hai nhà xưởng khác, khôi phục lại. F07 kiểm tra sân thể thao có mái che cần giải trình và đếm mục Manager phải xem.
- T04. Kiểm thử quy tắc số lượt 39/40/49/50/51, dịch vụ 0/1/4/5/6, yêu cầu riêng 0/1/3/4 mỗi đối tượng và 9/10/11 mỗi đơn, điểm 0/1/5/6, ảnh chung 3/4. Kết hợp test PostgreSQL về ngưỡng 20 đối tượng, 5 ảnh mỗi đối tượng, 30 ảnh mỗi đơn và tranh chấp vị trí cuối. JPEG đúng 10 MiB và vượt một byte, tổng đúng 100 MiB và vượt một byte. Kiểm tra JSON UTF-8 đúng 2 MiB và vượt một byte trực tiếp ở lớp service bằng chuỗi đệm. MVC có giới hạn riêng cho từng trường.
- T05 và T06. Thử một danh sách có cả ảnh hợp lệ và ảnh không thuộc phạm vi. Ép lỗi ràng buộc ở điểm thứ hai của batch, kiểm tra giao dịch không để lại revision, thay đổi head hoặc điểm ghi dở. Lần thử đầu dùng sai bước tải ảnh và thiếu bản ghi yêu cầu đi kèm điểm thử. Sửa dữ liệu test và xác nhận đúng ràng buộc gây lỗi.
- T08. Hai chiều rộng dùng bộ chọn thật trên nháp đã lưu. Các thay đổi khi đo thời gian được giữ trong bộ nhớ của trang thử. Kiểm tra lại bản lưu bằng API và SQL. Hình chụp hiển thị trạng thái sau thao tác thử.

## Đối chiếu sau khi chạy Spring

Trên hai bản sao F04, cả 13 Order cũ đều có checksum nguyên vẹn. Khi so riêng 16 bảng, loại các dòng thử có mã P312 và các liên kết dịch vụ tương ứng. Có ba cột của dịch vụ cũ thay đổi trên bản sao chạy Spring là `default_price_computed_at`, `updated_at` và `version`. Bộ khởi tạo ChecklistPricingSeedInitializer gọi tính lại giá khi khởi động. Checksum các cột khác, gồm giá và tên dịch vụ, khớp bản đối chứng. Giữ nguyên cơ chế tính giá. DB demo và bản đối chứng không cần loại ba cột này khi so với mốc đầu.

## Lịch sử kiểm thử trước lần bổ sung

| Bộ kiểm tra | Kết quả |
|---|---|
| BE toàn bộ bằng verify.py | Lần đầu chạy 2.468 test, 19 lỗi, 0 bỏ qua. Sau khi bổ sung OrderServiceReader vào ngữ cảnh test checklist và mock cho kiểm thử quyền dashboard, clean verify đạt 3.000/3.000, 0 bỏ qua. check_reports đạt |
| BE sau sửa aggregate | Lượt toàn bộ bắt đầu trước bản sửa. Chạy clean verify riêng toàn bộ nhóm Order trên mã cuối đạt 219/219. Chạy mục tiêu trên bản sao đạt 58/58. Không cộng các bộ có ca trùng |
| F04 và rollback | Hai harness riêng đều đạt. Khi chạy thử ban đầu đã sửa dữ liệu định danh thử và câu SQL tạo fixture. Điều chỉnh kỳ vọng đọc nháp theo controller chỉ đọc khi tắt wizard |
| Vitest | Lượt toàn bộ đạt 3.544/3.545 trong 469 tệp, 0 bỏ qua. Một ca expired weather trong MissionDetailPage.test.tsx chưa quan sát được lệnh startMission. Chạy riêng cả tệp với một worker hai lần đều đạt 26/26. Chưa xác định nguyên nhân, giữ nguyên test và luồng bay |
| Lint, typecheck, build | Sửa lỗi no-undef trong script đo bằng cách import performance từ node:perf_hooks. ESLint chạy lại đạt. tsc -b và Vite build đạt. Còn cảnh báo kích thước bundle, eval trong thư viện, jsdom và tương thích React của Ant Design |

## Dữ liệu và hồi quy

- T01 và T07. Khôi phục bản dump vào container riêng trên loopback. Bổ sung migration giới hạn khu vực còn thiếu trên bản sao. Chạy bộ `verify_phase3.sql` bằng psql trên bản đối chứng và bản thử F04. Cả 13 Order cũ vẫn thuộc SINGLE_SERVICE. Bản F04 có thêm một Order OBJECT_SERVICES tạo riêng cho kiểm thử.
- So khớp số dòng và checksum nội dung trước và sau trên DB demo và bản đối chứng. So riêng service_model vì cột này được bổ sung khi nâng cấp. Cả 16 bảng khớp gồm orders, missions, order_checklist_items, quotes, quote_items, invoices, payments, order_contracts, order_deliveries, order_execution_plans, users, services, service_checklists, checklist_definitions, deliverable_types và service_deliverables.
- Sau khi kích hoạt thử, chạy lại các migration danh mục và mô hình dịch vụ. Checksum của object_service_profiles, order_drafts, order_scope_revisions, order_review_issues và order_service_config_history đều giữ nguyên.
- T02, T03 và T08. Qua API của FE, Admin xem trước và áp dụng 6 ứng viên, Customer lưu F04 với 3 đối tượng, 3 lượt dịch vụ và 3 điểm quan tâm. Tải lại và mở nháp bằng wizard thật. Dùng nháp tạo revision thử để Manager đọc danh sách, chi tiết và lịch sử qua API thật. Các bước cấu hình và lưu dùng hàm FE trong trang kiểm thử riêng. Chưa thao tác thủ công qua mọi màn hình.
- Phát hiện HTTP 400 khi polygon mới không gửi `aggregate`. BE mặc định trường tùy chọn này thành false và giữ nguyên giá trị true nếu có. Có kiểm thử hồi quy HTTP và đã chạy lại F04.
- T05 và T06. Sau khi tắt wizard, ghi nháp, quản trị và review, Customer vẫn đọc được nháp của mình. BE chặn ghi và chặn Manager đọc nháp Customer. Cả hai vai trò vẫn xem được lịch sử đơn đã có, không nhận danh sách vấn đề nội bộ khi tắt review. Thử rollback bằng cờ trên cùng schema. Không chạy downgrade hay thay image.
- T08. Playwright qua 8 tổ hợp cho bộ mô phỏng và 8 tổ hợp trình bày Manager trên dữ liệu F04. Desktop 1360 và mobile 390 px, Việt và Anh, có và thiếu managerReview. Không tràn ngang. API review-issues được gọi 1 hoặc 0 lần tương ứng. Kiểm tra Enter, Escape, ảnh lỗi 404 và thử lại trong bộ mô phỏng. Nhánh ẩn review ở trình duyệt bỏ trường phản hồi để kiểm tra UI. Cờ BE được kiểm chứng riêng bằng Phase3RollbackHarness.
- Mô phỏng xác thực bên ngoài bằng JWT thử cho danh tính seed của từng vai trò. Dùng Spring Security, controller, service và PostgreSQL thật cho F04. Cô lập Cognito, S3 và scheduler. Không gọi AWS thật, không gửi đơn đa dịch vụ thật, không tạo báo giá hoặc thanh toán thử trên demo.

## Hiệu năng T04

Mỗi tình huống có 2 lượt làm nóng rồi 20 mẫu, p95 là mẫu thứ 19 sau sắp xếp. Đo ở tầng service với PostgreSQL trên bản sao, cập nhật nháp có sẵn. Kích thước JSON tính từ yêu cầu lưu đầu tiên. Ảnh là metadata trong DB. Không tính upload, mạng ngoài hay tải bản đồ.

| Đối tượng / lượt / POI / ảnh | JSON (byte) | Lưu p95 | Kiểm tra dịch vụ p95 | Tải lựa chọn p95 |
|---|---:|---:|---:|---:|
| 1 / 1 / 5 / 2 | 2.170 | 159,70 ms | 105,69 ms | 130,69 ms |
| 20 / 50 / 250 / 30 | 61.172 | 194,37 ms | 132,43 ms | 134,81 ms |

Cả hai mẫu ghi nhận lần lượt 29, 8 và 10 lần tạo statement JDBC ở lượt cuối. Bộ đếm đo prepareStatement và createStatement, không đo số lần trao đổi qua mạng. Test cảnh báo khi mẫu lớn vượt quá mức tối đa của mẫu nhỏ hơn 2 statement cho cùng thao tác. Bộ P2 cùng lượt đo một đối tượng mất 86,72 ms để lưu và 38,83 ms kiểm tra hình, gần mốc cũ 83 và 34 ms. P3 có thêm dữ liệu dịch vụ nên hai phép đo có khối lượng khác nhau.

Ghi snapshot theo batch giảm số lần tạo statement từ 769 xuống 26 trên cùng dữ liệu F08. P95 trước thay đổi là 669,93 ms, lượt đo sau khi bổ sung kiểm tra khôi phục là 267,21 ms. Mỗi mẫu đo ghi revision và đọc báo cáo trong giao dịch rollback, không tính commit hoặc toàn bộ thời gian HTTP. Lần cuối ghi nhận 76 MiB heap đang dùng của JVM, không phải mức đỉnh. Báo cáo Manager đọc 2 statement, p95 đạt 19,98 ms.

| Thao tác với 20 đối tượng | P95 | Statement JDBC lượt cuối |
|---|---:|---:|
| Xem trước gỡ yêu cầu chung | 132,34 ms | 21 |
| Gỡ 20 lượt dịch vụ | 246,93 ms | 86 |
| Đọc điểm khôi phục và khôi phục 50 lượt | 332,30 ms | 54 |

| Chrome, nháp F04 | Đổi đối tượng | Tìm | Gỡ | Thêm | Mở yêu cầu | Tổng hợp |
|---|---:|---:|---:|---:|---:|---:|
| Desktop 1360 px | 48,59 | 35,42 | 35,13 | 42,29 | 75,83 | 46,70 |
| Mobile 390 px | 52,40 | 33,09 | 37,97 | 39,98 | 74,52 | 44,02 |

Các giá trị FE là p95 tính bằng ms từ thao tác Playwright đến khi DOM đạt trạng thái mong đợi. Mở bộ chọn tải một lần service-options cho F04. Sau đó không tải lại danh mục trong 44 vòng thao tác gồm cả làm nóng. Mốc chọn của P2 là 84/74 ms trên hai chiều rộng, thao tác khác với đổi đối tượng ở bước dịch vụ. Chưa đo cache lạnh, tỷ lệ cache hệ thống, truyền ảnh thật qua S3, tải tile và thông lượng khi nhiều người dùng đồng thời. Chưa xác minh image GHCR dự phòng hoặc thử gửi Order mới trên môi trường thật.

## Cách chạy lại

1. Dùng checkout tạm không có .env. Chạy `python deploy/odms/verify.py` ở gốc BE. Script tự tạo PostGIS riêng, chạy Maven clean verify, kiểm tra báo cáo và hủy container. FE chạy `npm test`, `npm run lint` và `npm run build` gồm tsc -b. Chạy `node e2e/phase3/matrix.mjs` với Chrome đã cài.
2. Chuẩn bị bản sao riêng đã nâng cấp schema và có ba tài khoản seed Admin, Manager, Customer cùng một Order PENDING. Chạy `psql -X -f src/main/resources/seeddata/migrations/verify_phase3.sql` trong module BE với kết nối trỏ đến bản sao. Tạo thêm DB odms_p312_copy từ bản đối chứng. Chỉ trong phiên psql của DB thử này, đặt `SET odms.isolated_test = 'on'` rồi chạy `\i src/test/resources/sql/prepare_phase3_copy.sql`.
3. Dùng cấu hình thử của verify.py với giá trị giả cho các dịch vụ ngoài. Đặt P312_JDBC_URL và SPRING_DATASOURCE_URL cùng bằng `jdbc:postgresql://127.0.0.1:<port>/odms_p312_copy` và đặt thông tin xác thực datasource của bản sao. Chạy `mvnw.cmd -Dtest=Phase3AcceptanceHarness test` trong module BE. Khi target/p312/session.properties xuất hiện, chạy `node e2e/phase3/acceptance.mjs "<đường dẫn tuyệt đối đến module BE>/target/p312"` ở FE. Chỉ dùng thư mục làm việc riêng, không chia sẻ tệp phiên.
4. Sau khi trình duyệt hoàn tất chạy `psql -X -f src/test/resources/sql/verify_phase3_copy.sql` trên odms_p312_copy. Chạy `mvnw.cmd -Dtest=Phase3RollbackHarness test` trên chính DB đó. Kiểm tra lại bằng script trên và verify_phase3.sql. Hai harness chạy theo yêu cầu, tách khỏi bộ test mặc định. Hủy container thử khi xong.

## Minh chứng

[Chọn dịch vụ desktop](phase-3-12/picker-1360.png) · [Chọn dịch vụ mobile](phase-3-12/picker-390.png)

[Customer mở lại nháp](phase-3-12/customer.png) · [Manager desktop](phase-3-12/1360-vi-true.png) · [Manager mobile](phase-3-12/390-vi-true.png) · [Mobile khi ẩn review](phase-3-12/390-vi-false.png). Thư mục ảnh có đủ 8 tổ hợp Manager.
