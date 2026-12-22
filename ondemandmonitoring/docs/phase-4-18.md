# P4-18 · Nghiệm thu checklist theo đối tượng

## Phạm vi kiểm thử

Ngày 20/12/2026, Windows, Ryzen 7 5800H, RAM 16 GiB, JDK 21, Node 22, Chrome và PostgreSQL 17/PostGIS trong Docker trên loopback. Dùng nguồn BE và FE đang làm việc, tách thư mục Maven khỏi .env. Dữ liệu lấy từ pg_dump chỉ đọc. Các kết nối Cognito, S3, lập lịch và AI trong kịch bản trình duyệt dùng mock hoặc tắt. Không nhập khóa AWS hay phiên đăng nhập thật.

## Cách chạy lại

1. Dùng checkout sạch không có .env để chạy `python deploy/odms/verify.py`. Mỗi lần tạo các DB tạm trong container riêng. Tên odms_p2_copy dành cho fixture mới từ template1 để kiểm tra snapshot có thể chạy với điều kiện an toàn. Không đổi tên DB phát triển. Kiểm tra cả báo cáo sau Maven.
2. Trên bản sao độc lập, dùng các migration P2, P3 và hướng dẫn P4-13 đến P4-17. Dùng psql với ON_ERROR_STOP, chỉ đặt odms.isolated_test=on trong phiên thử. Trước V3 chạy verify_phase4_baseline và test_phase4_draft_boundary, sau catalog chạy test_phase4_rule_lifecycle, test_phase4_evidence, test_phase4_v3_migration. Sau khi nâng schema chạy verify_current_schema và test_checklist_snapshot. Các script kiểm thử SQL ở src/test/resources/sql, chạy script dùng \\ir trong thư mục migration.
3. Dùng bản sao tên odms_p312_copy có tài khoản seed cho Phase3AcceptanceHarness. Đặt P312_JDBC_URL và datasource vào đúng DB trên 127.0.0.1. Chỉ trong tiến trình thử bật các cờ ODMS_OBJECT_CHECKLISTS_ENABLED, DRAFT_ENABLED, BULK_ENABLED, POI_ENABLED, SNAPSHOT_SANDBOX, REVIEW_ENABLED, AI_ENABLED cùng tiền tố ODMS_OBJECT_CHECKLISTS_, đặt AI_PROVIDER=mock. Chạy `mvnw.cmd -Dtest=Phase3AcceptanceHarness test`. Không chia sẻ session.properties.
4. Khi harness sẵn sàng, từ repo web chạy `node e2e/phase3/acceptance.mjs <đường-dẫn-tuyệt-đối-tới-target/p312> --checklists`. Kiểm tra HTTP qua proxy loopback và các component thật. Admin kích hoạt AREA_MONITORING và phát hành GEN01. Customer tạo nháp hai công trình qua API, nâng V2 lên V3, mở lại, xác nhận bằng UI và tạo snapshot qua API sandbox. Manager tải chi tiết và xem cả Alpha, Beta qua API review đúng scope. Danh sách checklist legacy của OBJECT_SERVICES phải rỗng. Chạy verify_phase4_acceptance.sql trên bản sao để xác minh liên kết, hai item_key, hai application_id và DRAFT revision 0.
5. Kiểm tra rollback bằng hai DB dùng một lần odms_p418_before_copy và odms_p418_after_copy có schema đã nâng. Lấy bản trước khi ghi V3 và bản sau khi chạy trình duyệt. Chép riêng Phase4RollbackHarness.java vào cùng package test trong checkout dự phòng, đặt P418_JDBC_URL và datasource đến từng bản sao, chạy `mvnw.cmd -Dtest=Phase4RollbackHarness test` cho mỗi bản. Chạy lại verify_phase4_acceptance.sql trên bản sau. Không hạ schema, không khôi phục unique cũ.
6. Chạy `npm run test`, `npm run build` (gồm tsc -b), `node e2e/phase4/matrix.mjs` trong repo FE. Đóng và hủy đúng container kiểm thử sau khi đối chiếu dữ liệu.

## Kết quả và lỗi phát hiện

- Maven verify chạy toàn bộ 3.061 test. Lượt đầu 3.060 đạt, 1 bỏ qua vì tên DB không khớp điều kiện chạy snapshot. Bước kiểm tra báo cáo phát hiện đúng. Sau khi sửa cấu hình fixture, chạy lại 18 lớp trên container mới với 128/128 đạt, gồm toàn bộ lớp dùng ODMS_TEST_JDBC_URL. Tổng hợp theo test sau chạy lại đạt 3.061/3.061, verify.check_reports() đạt, JAR đóng gói thành công. Các lượt chạy lại và harness riêng không cộng vào tổng này.
- Vitest đạt 3.603/3.603 trong 484 file. tsc -b và vite build --outDir tới thư mục tạm đạt. Lần gọi qua npm trên PowerShell đã mất tham số --outDir nên chạy lại trực tiếp hai lệnh. Vite cảnh báo chunk trên 500 kB và eval trong lottie-web. jsdom chưa mô phỏng đầy đủ pseudo-element và phát media.
- Đối chiếu trước/sau số dòng và checksum theo nội dung của 187 bảng public trên DB demo, ngoại trừ spatial_ref_sys. Không có sai khác. Hai container thử nghiệm đã được hủy.
- FE thiếu ready và acceptWarnings làm Jackson trả HTTP 400. Đã gửi false khi xem trước/lưu thông thường, giữ lựa chọn xác nhận tường minh. Nhóm FE checklist chạy lại đạt 41/41. ESLint không báo lỗi trên các tệp đã kiểm tra, hai JSX của công cụ trình duyệt nằm ngoài cấu hình lint.
- Order sandbox thiếu kế hoạch thực hiện làm GET chi tiết ở bản dự phòng trả HTTP 500. Tạo kế hoạch cùng giao dịch khi tạo mới, kiểm tra gửi lặp và thay revision không tạo thêm kế hoạch. OrderDraftPostgresTest trên bản sao đạt 43/43. Chrome đạt kịch bản ba vai trò sau khi sửa.
- Các kiểm tra SQL trên đều đạt. Bản dựng từ main local 2b341794 đọc đủ ID checklist qua GET chi tiết với quyền Manager cho 13 Order cũ trước khi có V3, sau đó 13 Order cũ và 2 Order V3 có GEN01 trên hai đối tượng. Hai Order thử đến từ hai lượt kiểm tra giao diện. Trạng thái 13 Order, 11 Mission và 25 checklist cũ khớp trên cả bốn bản đối chiếu. Kiểm tra SQL sau rollback đạt.
- P95 với 20 mẫu ở tầng controller/service, preview 1/20 đối tượng 34,33/41,04 ms, lưu 72,74/103,86 ms, Manager revision 1/2 là 99,78/121,03 ms. Chrome VI/EN ở 390 và 1360 px, P95 cao nhất chọn 34 ms, chuyển 46 ms, mở chi tiết 41 ms. Tham khảo cách đo ở [P4-17](phase-4-17.md).

## Quyết định phát hành

Giữ cờ ứng dụng mặc định tắt. Chỉ mở các cờ wizard, Admin, dịch vụ, checklist, review, POI, bulk và AI mock trong môi trường thử. SNAPSHOT_SANDBOX giới hạn trên DB dùng một lần. Không mở ODMS_OBJECT_SERVICES_SUBMIT_ENABLED. Giữ chặn phát hành cho đến khi xác minh đúng image dự phòng, quyền ghi của luồng cũ và các luồng phụ thuộc. Nếu cần quay lui sau khi có V3, ngừng ghi và giữ nguyên schema, ưu tiên sửa tiến.

Kịch bản này xác minh API và UI theo vai trò với định danh giả lập. Đăng nhập Cognito, dữ liệu S3 thật, gửi Order thật, khảo sát, báo giá, hợp đồng, phân bổ Mission, thanh toán và nghiệm thu WF-05 xuyên suốt chưa được kiểm chứng cho V3. Các tính năng sau Phase 4 chỉ có kiểm tra hồi quy hoặc hợp đồng dữ liệu ở phần đã có.
