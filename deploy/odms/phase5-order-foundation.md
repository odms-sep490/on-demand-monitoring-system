# P5-00 và P5-01 · Phạm vi trước khi gửi Order

Mốc đọc mã ngày 20/12/2026 trên nhánh feat/customer-order-flow, BE f37295c4 và FE 1bf470a2. Cả hai cây làm việc đã có thay đổi Phase 1–4 chưa commit. Hai mã Git chỉ xác định HEAD. Trước khi sửa, OrderDraftPostgresTest đạt 43/43 và ObjectServiceOrder.test.tsx đạt 3/3. Không có lỗi nền trong hai bộ này. Vitest ghi cảnh báo jsdom về getComputedStyle với pseudo-element.

## Bản đồ phụ thuộc

| Điểm vào | Xử lý và dữ liệu | Consumer hoặc giới hạn |
| --- | --- | --- |
| POST /api/orders | OrderController.createOrder → OrderService.prepareOrder khóa dịch vụ → OrderRepository.save → checklistSnapshots.capture và reviewRecords.initialize → orders, order_checklist_revisions, order_checklist_items | Customer, vẫn gửi một serviceId |
| GET /api/orders/mine, /managed và /{orderId} | OrderService và OrderServiceReader đọc theo service_model, lấy head và summary khi có nhiều dịch vụ | customerApi, mapOrder, ordersApi, OrderDetailPage và OrderReviewPage |
| /api/order-drafts | OrderDraftController → OrderDraftService → OrderDraftRepository → order_drafts, nguồn đối tượng và ảnh tham khảo | Wizard theo chủ nháp, kiểm tra version |
| /api/order-drafts/{id}/checklists/draft | ChecklistDraftController → ChecklistDraftService → nháp V3, quy tắc đã công bố, POI và recovery | Bản nháp chưa tạo Order |
| /api/orders/{order}/scope-revisions/{scope}/checklist-review | ManagerChecklistReview → odms_checklist_review_targets, order_checklist_review_events và proposals | MANAGER có canViewOrder, kiểm tra phiên bản |
| sandbox-snapshots và readiness | ChecklistSnapshotSandbox → ScopeRepository.append → odms_project_checklist. ChecklistReadiness đọc odms_trial_item_inputs và ghi order_checklist_trial_handoffs | Chỉ sandbox có bảng trial cùng schema với orders và DB mang tên bản sao. Schema chính thức có odms_live_order luôn bị chặn |
| Ảnh và job | DraftReferenceRepository → order_draft_references. ScopePhotoStore kiểm tra bucket, key và sao chép theo order_scope_files. DraftReferenceCleanup.sweep dọn tham chiếu. OsmCache và OsmSearch xử lý dữ liệu bản đồ | Không khởi động Spring, scheduler, SQS, S3, AI hoặc worker trên DB sao chép |

Tên cấu hình cần kiểm tra khi triển khai gồm ODMS_OBJECTS_ADMIN_ENABLED, ODMS_OBJECTS_WIZARD_ENABLED, ODMS_OBJECTS_SCOPE_READ_ENABLED, ODMS_OBJECT_SERVICES_ADMIN_ENABLED, ODMS_OBJECT_SERVICES_DRAFT_ENABLED, ODMS_OBJECT_SERVICES_READ_ENABLED, ODMS_OBJECT_SERVICES_REVIEW_ENABLED, ODMS_OBJECT_SERVICES_SUBMIT_ENABLED, ODMS_OBJECT_CHECKLISTS_ENABLED, ODMS_OBJECT_CHECKLISTS_DRAFT_ENABLED, ODMS_OBJECT_CHECKLISTS_BULK_ENABLED, ODMS_OBJECT_CHECKLISTS_POI_ENABLED, ODMS_OBJECT_CHECKLISTS_REVIEW_ENABLED, ODMS_OBJECT_CHECKLISTS_SNAPSHOT_SANDBOX, ODMS_OBJECT_CHECKLISTS_AI_ENABLED, AWS_S3_BUCKET, AWS_S3_PREFIX và MEDIA_SQS_ENABLED. Giữ submit mới và sandbox tắt ở môi trường thật.

## Cài mới và nâng cấp

1. Cài mới cần có schema nền ODMS gồm bảng người dùng, dịch vụ, đơn, đánh giá vùng, checklist và các extension PostgreSQL. Khi nâng cấp, sao lưu và kiểm tra trên bản sao trước. Dừng ghi trong cửa sổ migration. Không dùng ddl-auto=create trên DB đang có dữ liệu.
2. Dùng psql -X -f với file ondemandmonitoring/src/main/resources/seeddata/migrations/phase5_order_foundation.sql trên DB đích đã kiểm tra. Đây là bước triển khai thủ công. Không chạy file sandbox, readiness hoặc test cùng manifest. Khóa advisory trùng với ObjectCatalogSchema và OrderServiceModelSchema.
3. Manifest chạy giới hạn vùng → mô hình legacy → danh mục, nháp, ảnh, scope → dịch vụ và quy tắc checklist → V2/V3, recovery, POI → review → snapshot, projection và trigger. Trigger deferred kiểm tra sau khi ghi xong head và các dòng con. Với checklist không chọn, giữ nguồn và không tạo việc. Order legacy cần service_id và không cần scope. OBJECT_SERVICES yêu cầu service_id rỗng, head V2 và checklist OBJECT_BASED V3 cùng phiên bản.
4. DDL chính nằm trong một giao dịch. Index checklist_sources_by_item chạy CONCURRENTLY sau commit. Nếu bước này lỗi, kiểm tra indisvalid trước khi thử lại, xử lý riêng index không hợp lệ. Không xóa dữ liệu hay ép service_id về NOT NULL sau khi có đơn nhiều dịch vụ. Chưa bật gửi đơn V3 trong P5-01.

## Kiểm chứng cô lập

Chạy từ bản sao mã nguồn sạch, không mang theo .env, token hoặc URL dịch vụ. Cần Docker local, image odms-ci-pg:phase12, JDK 21 và JAVA_HOME. Chạy OrderDraftPostgresTest bằng môi trường tạm của deploy/odms/verify.py trước để tạo report Surefire trong cùng checkout. Sau đó chạy python deploy/odms/verify_phase5.py. Chương trình dùng classpath của report để chạy ValidateOrderSchema độc lập.

- Nguồn duy nhất là ondemand-postgres / ondemand, đọc qua PGOPTIONS mặc định chỉ đọc và pg_dump. Không nhận URL ghi từ ngoài. Bản dump truyền qua pipe tới container mới, cổng ngẫu nhiên chỉ bind loopback, xóa container và volume tạm trong finally.
- So sánh 187 bảng public ngoài spatial_ref_sys, gồm khóa và tất cả cột gốc, đếm dòng và băm từng dòng JSONB theo thứ tự ổn định. Dấu SHA-256 tổng hợp trước và sau là `70d0340338daa2dfb1255b6bf3838d3ebd884c0f653e234f4f2f21d2032b9506`. Không dùng giá trị này làm hằng kiểm thử vì dữ liệu có thể thay đổi giữa các lần chạy.
- Chạy manifest hai lần trên bản sao đầy đủ và trên schema nền trống lấy bằng pg_dump --schema-only. Kiểm tra Hibernate validate, cột nullable, index và chặn cả hai migration trial. DB trống dùng role và user tổng hợp. Fixture SQL chạy trong giao dịch rollback. Không dùng các tài khoản demo để đăng nhập.

## Kết quả ngày 20/12/2026

| Bộ kiểm tra | Kết quả |
| --- | --- |
| ChecklistPostgresTest, ManagerChecklistReviewTest, OrderDraftPostgresTest, ObjectServicePostgresTest, OrderServiceReaderTest, OrderChecklistSnapshotServiceTest và OrderServiceTest | 122 đạt, 0 bỏ qua trên PostgreSQL tạm độc lập |
| python -B -m unittest deploy.odms.test_verify_phase5 | 3 đạt, chặn cấu hình ngoài, Docker remote và DB đích sai |
| Bản sao có dữ liệu và schema trống | Mỗi DB validate 122 entity, chặn legacy thiếu dịch vụ, thiếu head, lệch revision, ID sandbox và cài schema trial |
| Projection tổng hợp | Hai dịch vụ chung GEN01 tạo một việc với hai nguồn. GEN02 không chọn giữ nguồn mà không tạo việc |
| FE | 28 test đạt trong 6 file, tsc -b và ESLint trên 3 file TSX đạt |

Lần chạy hồi quy đầu phát hiện guard tìm bảng trial cố định trong public. Đã sửa để đối chiếu schema của bảng orders với bảng trial và chạy lại thành công. Không chạy toàn bộ bộ test dự án, không áp dụng DDL vào DB demo.
