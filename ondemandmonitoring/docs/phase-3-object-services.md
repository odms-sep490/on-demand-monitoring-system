# P3-00 và P3-01 · Dịch vụ theo đối tượng

## Phạm vi và đường đi của dữ liệu

- Luồng hiện hành đi từ CreateOrderPage, useCreateOrderWizard, ServiceStep và ServicePicker tới orderApi, OrderController, OrderService và serviceRepository.findByIdForUpdate. Order.service vẫn bắt buộc. OrderMapper đọc service.id. OrderChecklistUpdateService tiếp tục dùng serviceId của đơn khi bổ sung. MiMi, OrderReviewPage, báo giá, hợp đồng, thanh toán và thống kê vẫn dùng mô hình này.
- ObjectDraftWizard và objects/draft.ts gọi OrderDraftController → OrderDraftService → OrderDraftRepository theo chủ nháp. Kho hiện tại đọc schema_version=1, OBJECTS/READY. ScopeSubmission kiểm tra một đối tượng và serviceId. ScopeHistory đọc các phiên bản đã gửi. Không đưa DTO V2 vào đường ghi V1.
- Endpoint mới duy nhất là GET /api/monitoring-objects/service-features, theo ApiResponse.data cho ADMIN, CUSTOMER, MANAGER. Năm boolean admin, draft, read, review, submit chỉ phản ánh cấu hình. Chưa gắn loader vào wizard. Lỗi đọc cờ ở FE trả tất cả tắt.
- ODMS_OBJECT_SERVICES_{ADMIN,DRAFT,READ,REVIEW,SUBMIT}_ENABLED mặc định false. Admin cần cờ Admin P2. Đọc cần wizard hoặc scope-read P2. Ghi nháp cần đọc và wizard P2. Review cần đọc. Bật submit mới sẽ bị từ chối khi khởi động. Không thay đổi cờ gửi của P2.
- Hợp đồng ObjectServiceContract.DraftV2 tương ứng objectServices/contract.ts. Hai bản draft-v2.fixture.json trong hai repo phải cùng nội dung khi sửa hợp đồng. ID dịch vụ của một lượt V2 là UUID profile, catalogServiceId là liên kết tới services.id. Không truyền UUID profile vào serviceId của đường tạo đơn cũ. Nguồn CATALOG/CUSTOM loại trừ nhau, lý do cặp sắp xếp theo UUID không dấu như PostgreSQL. ValidationResult định vị lỗi theo step, objectId, applicationId, field. V2 chưa có API lưu.

## Mốc tích hợp tiếp theo

| Task | Đường dẫn dự kiến và quyền |
|---|---|
| P3-02 | ADMIN GET/PUT /api/admin/monitoring-objects/service-config, expectedVersion, cập nhật và ghi diff cùng giao dịch. Dùng chung cho ServicesTab và ObjectCatalogTab |
| P3-03–05 | CUSTOMER chủ nháp GET /api/order-drafts/{id}/service-options và POST .../services/validate. Chỉ mở V2 sau M02. Chặn ghi đè bằng V1 |
| P3-06–08 | CUSTOMER chủ nháp POST .../changes/preview, POST .../changes/apply, GET .../recovery |
| P3-09–11 | Đọc scope theo quyền trên Order. GET /api/orders/{order}/scope-revisions/{revision}/review-issues chỉ dành cho Manager được phép. Không cho Manager đọc nháp |

## M01

Chạy sau schema ứng dụng và sáu migration P2 trong [hướng dẫn P2](monitoring-object-catalog.md). ObjectCatalogSchema dùng cùng giao dịch và advisory lock. Chỉ bật khi cả hai cờ Admin cùng bật. Kiểm tra lại bằng verify_object_services.sql và verify_order_scopes.sql. Rollback tính năng bằng cách tắt cờ, giữ nguyên bảng.

- object_service_profiles giữ chín định nghĩa tách khỏi danh sách bán và giá cũ. Chỉ liên kết AREA_MONITORING và FOREST_MONITORING bằng mã khi có lúc khởi tạo. Nếu catalog nền trống, giữ liên kết null để Admin xác nhận sau. Không tự gắn lại khi xóa hoặc tạo lại dịch vụ. Sáu ứng viên pilot, ba dự phòng, tất cả mặc định inactive.
- Chỉ phiên bản 0 của order_service_settings chạy seed. Không thêm lại ô đã xóa. monitoring_object_type_services chứa hướng dẫn, lý do, thứ tự và phiên bản. service_combination_rules chỉ lưu ngoại lệ với a < b. order_service_config_history có version riêng vì lịch sử P2 lưu snapshot cấu hình đối tượng.
- ObjectServiceRepository.load đọc cùng snapshot. ObjectServicePolicy tính điều kiện từ dịch vụ nền, loại đang hoạt động có R/A, checklist và đầu ra thực. Admin cần kiểm tra blockers trước khi bật. Khi mất liên kết, selectable trả false. Chỉ dùng options cho loại đã được P2 xác nhận. Thiếu cấu hình trả REVIEW_REQUIRED, loại mới chưa có ô được dùng mặc định hợp lệ nếu Admin đã đặt. Lựa chọn tắt luôn bị chặn. Admin chưa được nâng trần 50 trước khi kiểm thử 500 POI.
- Chưa tự tạo liên kết cho S4002 tiến độ và S4003 kiểm tra mặt ngoài. S4020 là yêu cầu chụp ảnh. S4008 thuộc nhà xưởng. Giữ nguyên các liên kết cũ để rà nghiệp vụ checklist P4.

## Kiểm chứng cục bộ ngày 19/12/2026

Hai DB PostgreSQL/PostGIS riêng trong container tạm. odms_p2_copy khôi phục bằng pg_dump/pg_restore. odms_p2_empty chỉ nhận schema nền. Áp dụng P2 rồi M01 hai lần. So sánh 78 ô theo đúng 13 hàng của kế hoạch, 19 R, 18 A, 41 X. Không seed B hay ngoại lệ. Trên bản sao, chỉ hai profile khu vực và rừng đã có nguồn checklist và đầu ra hợp lệ. Trên DB trống chưa có liên kết.

Baseline của các cột public trước P2/M01 gồm 2.509 cột. Dấu MD5 của tên bảng, cột, kiểu, nullable và thứ tự cột theo bảng là 321a5d0aeb3b819ee9f11e27ec72d7d0. Không mất hoặc đổi cột cũ. So sánh toàn bộ hàng bằng MD5 của chuỗi băm to_jsonb từng hàng đã sắp thứ tự. Kết quả khớp cả 16 bảng và phép nối tên dịch vụ theo đơn.

| Nhóm | Dữ liệu giữ nguyên |
|---|---|
| Catalog | 4 services, 21 checklist_definitions, 19 service_checklists, 3 deliverable_types, 11 service_deliverables |
| Nghiệp vụ | 13 orders (11 công trình, 2 nhà xưởng), 13 order_execution_plans, 25 order_checklist_items, 11 missions, 11 order_deliveries |
| Tài chính và tài khoản | 11 quotes, 19 quote_items, 11 invoices, 11 payments, 11 order_contracts, 14 users |

Chạy trong bản sao source không có .env. Cấu hình ODMS_TEST_JDBC_URL trên loopback cổng tạm, ODMS_TEST_DB_USER và ODMS_TEST_DB_PASSWORD theo P2. Test ObjectServicePostgresTest dùng schema ngẫu nhiên và rollback. Lệnh tối thiểu từ thư mục Maven là mvnw.cmd "-Dtest=ObjectService*Test,ObjectCatalogGateTest,ObjectCatalogPostgresTest,OrderDraftPostgresTest" test. FE chạy npm run typecheck và npm test -- objectServices CreateOrderFlow ScopeSubmit ObjectCatalog ScopeHistory. Mock FE và test BE độc lập. Chưa kiểm thử E2E runtime hay thay đổi dữ liệu demo.

Kết quả các nhóm test đã chạy trên phiên bản cuối gồm 353/353 BE trên bản sao, 54/54 BE trên DB trống và 119/119 FE trong 18 file. Hai lượt BE có ca trùng nhau. TypeScript toàn FE, ESLint và Prettier cho các file TypeScript mới đều đạt. verify_current_schema.sql trên bản sao đạt. Cảnh báo jsdom về pseudo-element và cảnh báo Unsafe từ Lombok không làm thất bại lượt kiểm thử. Đây là kiểm thử theo phạm vi P3-00/01 và hồi quy chọn lọc.

## P3-02 · Quản trị dịch vụ theo đối tượng

Dùng hai cờ BE ODMS_OBJECTS_ADMIN_ENABLED và ODMS_OBJECT_SERVICES_ADMIN_ENABLED cùng hai cờ FE VITE_ODMS_OBJECTS_ADMIN_ENABLED và VITE_ODMS_OBJECT_SERVICES_ADMIN_ENABLED. Các cờ mặc định tắt. Khi cả hai cờ FE bật, FE kiểm tra thêm quyền mở tính năng từ GET /api/monitoring-objects/service-features. Không cần bật wizard hay submit. Nếu tắt một cờ Admin ở BE, controller cấu hình không được đăng ký.

Vào Danh mục → Dịch vụ hoặc Cấu hình vận hành → Đối tượng giám sát, chọn Dịch vụ theo đối tượng. Khi sửa dịch vụ nguồn đã lưu, nút Cấu hình đối tượng giám sát mở cùng trình chỉnh sửa. Với dịch vụ nguồn chưa liên kết, chọn hồ sơ phù hợp rồi chọn dịch vụ nguồn. Lưu cấu hình và lưu biểu mẫu dịch vụ nguồn là hai thao tác riêng biệt.

- GET /api/admin/monitoring-objects/service-config chỉ cho ADMIN. Dữ liệu trả về gồm phiên bản danh mục P2, các loại đối tượng, dịch vụ nguồn, cài đặt, hồ sơ, ô ma trận, ngoại lệ và 10 lần thay đổi gần nhất.
- PUT cùng URL với preview=true nhận expectedVersion của settings, catalogVersion P2, các danh sách cells, profiles, rules và settings tùy chọn. Từng phần tử là trạng thái đầy đủ của phần tử đã sửa. Cặp dịch vụ được chuẩn hóa. Tắt ngoại lệ bằng active=false. Sao chép chỉ thay các ô có cấu hình ở loại nguồn.
- Lượt xem trước chạy các lệnh trong giao dịch luôn rollback. FE hiển thị chênh lệch. Xác nhận bằng PUT preview=false với cùng nội dung và previewToken gắn với người thao tác, phiên bản, thông tin nguồn và chênh lệch. BE tự kiểm tra lại, khóa hàng cài đặt theo thứ tự P2 rồi P3. Khi có xung đột trả HTTP 409. FE giữ bản sửa đến khi Admin xác nhận tải lại.
- Một lần lưu tăng một version và ghi một diff trong order_service_config_history. Không có migration DDL bổ sung. Kiểm tra bằng verify_object_services.sql và verify_admin_service_config.sql sau M01. Không chỉnh bảng dịch vụ nguồn, checklist, giá hay Order.
- Kiểm thử chọn lọc 19/12/2026 trên container riêng. 357/357 BE gồm 4 test ObjectServiceAdminPostgresTest trên schema riêng của DB bản sao, 95/95 FE hồi quy và 4/4 FE ServiceConfig với API giả lập. Đã kiểm tra hai giao dịch cạnh tranh, quyền, rollback, cập nhật sau preview, giới hạn, typecheck và lint phạm vi FE. Ba script verify_object_services, verify_admin_service_config và verify_order_scopes đạt trên DB bản sao và DB nền trống. Checksum 16 bảng và phép nối tên dịch vụ theo Order khớp baseline. Chưa chạy E2E trình duyệt kết nối BE thật.

## P3-03 · Nháp V2 và xem dịch vụ

### Phạm vi

Giữ envelope OrderDraft gồm id, version, updatedAt, expiresAt và body. Khi ghi dùng Save gồm id, version, body và convertId tùy chọn. Với V2, body giữ nguyên area, objects, reasons, catalogVersion và bổ sung schemaVersion=2, serviceConfigVersion, serviceApplications, customServiceRequests, pairReasons. Không ghi id hoặc version lần nữa trong JSONB. Summary có schemaVersion. Nháp V1 vẫn dùng OBJECTS và READY. V2 hỗ trợ thêm SERVICES và SERVICES_READY. Các bước khác OBJECTS đều phải vượt kiểm tra hình học và trường bắt buộc P2. Không cho gửi nháp V2 qua ScopeSubmission, kể cả khi step là READY.

- Bật ODMS_OBJECTS_WIZARD_ENABLED cùng ODMS_OBJECT_SERVICES_READ_ENABLED để đọc. Thêm ODMS_OBJECT_SERVICES_DRAFT_ENABLED để ghi V2. FE dùng VITE_ODMS_OBJECTS_WIZARD_ENABLED và VITE_ODMS_OBJECT_SERVICES_READ_ENABLED cùng cờ runtime BE. Mặc định tắt. Cần cấu hình dịch vụ hợp lệ ở P3-02 để có lựa chọn.
- ObjectCatalogSchema gọi M01 và add_order_drafts_v2.sql trong giao dịch khi bật đọc. M02 thay CHECK tại chỗ, không backfill, không đổi version hay ngày hết hạn của V1. Chạy verify_order_drafts_v2.sql sau migration. Khi rollback tắt DRAFT, giữ READ. Nếu tắt wizard BE, bật ODMS_OBJECTS_SCOPE_READ_ENABLED cùng READ để duy trì GET danh sách và chi tiết theo chủ nháp. Không gỡ M02 hoặc dùng client V1 để lưu nháp V2.
- Customer xem dịch vụ trên nháp đã xác nhận. Mở hoặc thu gọn bản xem trước không ghi dữ liệu. Nút lưu ở bước dịch vụ chỉ hiện khi cho phép ghi và yêu cầu xác nhận trước khi nâng V1 lên V2. Không chuyển ngược. Chỉnh khu vực hoặc thêm OSM giữ các trường V2. Nếu thay đổi làm mất đối tượng đang có dịch vụ, BE từ chối lưu để bảo toàn dữ liệu đến khi có xử lý thay đổi ở P3-08.
- GET /api/order-drafts/{id}/service-options?version=N đọc theo chủ sở hữu và phiên bản, trả danh sách dịch vụ đang dùng được, cấu hình theo loại, checklist và đầu ra, ngoại lệ, hạn mức và validation. Không gửi giá, liên kết dịch vụ nội bộ hay thông tin audit. FE chỉ giữ kết quả trong phiên xem của phiên bản đó.
- POST /api/order-drafts/{id}/services/validate?version=N nhận body V2 tùy chọn. Khi không có body sẽ kiểm tra nháp đã lưu. Phạm vi lấy từ nháp của Customer trên BE. Trả lỗi và cảnh báo có step, objectId, applicationId, field, code. Lưu chính thức vẫn kiểm tra lại toàn bộ. Xung đột trả 409, không tự ghi đè. FE giữ bản sửa, chỉ thử lại một lần với cùng version khi mất mạng hoặc lỗi server.
- P3-05 xử lý POI, ảnh cho lượt dịch vụ và yêu cầu riêng. P3-03 giữ ảnh tham khảo P2 theo đối tượng, từ chối lưu liên kết ảnh cấp dịch vụ hoặc điểm khi chưa có bộ kiểm tra M03. Chưa thay đổi báo giá hay gửi đơn.

### Kiểm chứng

Dùng DB bản sao và DB chỉ có schema nền, trong container PostgreSQL/PostGIS tạm. Kiểm tra M02 chạy lặp với một nháp V1 dựng trước migration, so sánh toàn dòng, thử bước V1 sai và V2 thiếu trường. OrderDraftPostgresTest kiểm tra API, giữ UUID, lý do, nguồn OSM và liên kết ảnh, phiên bản cũ, truy cập chéo, chỉ đọc và chặn gửi V2. FE dùng Vitest và transport giả lập, chưa chạy trình duyệt kết nối BE thật.

Ngày 19/12/2026, các nhóm kiểm thử chọn lọc đạt 360/360 BE trên DB bản sao và 61/61 trên DB nền trống. FE đạt 119/119 trên 20 file, sau đó 13/13 trên 3 file nháp khi bổ sung ca xác nhận chuyển đổi và mở lại. Hai lượt có ca trùng. TypeScript và ESLint phạm vi chỉnh sửa đạt. Checksum 16 bảng cùng kết quả nối dịch vụ của 13 đơn khớp baseline. Không bật cờ hoặc chạy migration lên demo.

## P3-04 · Chọn dịch vụ danh mục

Khi wizard P2 hoạt động, FE cần VITE_ODMS_OBJECT_SERVICES_READ_ENABLED và BE cần ODMS_OBJECT_SERVICES_READ_ENABLED cùng ODMS_OBJECT_SERVICES_DRAFT_ENABLED để sửa. Giữ nguyên mặc định tắt. Customer xác nhận chuyển nháp sang V2 rồi tự chọn dịch vụ trên từng đối tượng hoặc WHOLE_AREA. GET service-options trả thêm imageUrl tùy chọn. FE chỉ giữ URL trong phiên xem danh mục.

SERVICES cho phép lưu dở khi thiếu dịch vụ hoặc lý do. Lý do riêng nằm trên từng lượt. Lý do kết hợp gắn với hai applicationId cùng đối tượng theo thứ tự UUID. Gỡ dịch vụ sẽ gỡ lý do của các cặp liên quan. Không tái sử dụng applicationId cho đối tượng hoặc nguồn khác. LIMIT_WARNING báo khi đạt ngưỡng cấu hình. Tiếp tục kiểm tra trên BE và ghi SERVICES_READY với cùng phiên bản nháp. Có thể mở lại để chỉnh sửa. Chưa gửi đơn V2 hay tính giá.

Dùng JSONB M02. Chạy verify_order_drafts_v2.sql rồi verify_service_selections.sql ở chế độ chỉ đọc. Kiểm tra dịch vụ trùng, lý do cặp sai liên kết và đối tượng thiếu dịch vụ ở SERVICES_READY. Kiểm thử PostgreSQL dùng schema riêng trên bản sao. FE dùng Vitest với HTTP giả lập.

## P3-05 · Yêu cầu riêng, đầu ra, điểm quan tâm và ảnh

- Customer chọn **Yêu cầu khác** hoặc dùng lại yêu cầu đã có. Tên 5–150 và mô tả 20–2.000 ký tự sau khi bỏ khoảng trắng hai đầu. Lưu dở được phép. Khi xác nhận, từng lượt Khác phải chọn sản phẩm đang hoạt động hoặc yêu cầu tư vấn đầu ra. Dịch vụ danh mục chỉ nhận sản phẩm đang hoạt động đã liên kết. Đây là nguyện vọng, chưa xác định khối lượng và giá.
- Yêu cầu chung dùng một requestId. Tách riêng tạo requestId có sourceRequestId và một applicationId mới để giữ nguyên quy tắc định danh lượt. Giữ thông tin riêng của lượt đang tách. Khi dùng lại ở đối tượng khác chỉ chia sẻ nội dung và ảnh chung. Ghi chú, mục đích riêng, sản phẩm, tư vấn, POI và ảnh riêng thuộc từng lượt.
- Tối đa 5 điểm mỗi lượt, tọa độ WGS84. FE dùng hình đã lưu. BE dùng ST_Covers theo lô với PostGIS, nhận biên ngoài và loại phần nằm trong lỗ. Điểm đã lưu ra ngoài sau khi đổi hình phải sửa trước khi hoàn tất.
- M03a chạy sau M02 dưới cờ đọc dịch vụ. Tệp do P2 quản lý và giữ nguyên đường dẫn tải lên. Bảng order_draft_service_files liên kết theo nháp, đối tượng, loại phạm vi, mã phạm vi và tệp. Khóa ngoại ghép ngăn gắn tệp chéo nháp. Đồng bộ liên kết và JSON trong cùng giao dịch. Một ảnh dùng nhiều lần chỉ tính một lần trên mỗi đối tượng và một lần toàn đơn. Tối đa 3 ảnh chung mỗi yêu cầu. Khi tháo liên kết cuối, tệp chuyển DETACHED theo cơ chế dọn của P2.
- Chạy verify_service_reference_links.sql sau hai script kiểm tra P3-04. Khi tạm ngưng ghi, tắt cờ DRAFT và giữ READ. Không gỡ bảng khi còn nháp V2. Điểm khôi phục thuộc P3-06. Chưa mở gửi đơn V2.

## P3-06 · Xem trước và khôi phục

Áp dụng cho Customer sở hữu nháp V2 còn hoạt động khi được phép ghi. Không đổi đường ghi V1. Bước lưu tự động thông thường vẫn dùng API nháp. Các thao tác có nguy cơ mất dữ liệu như gỡ dịch vụ, gỡ liên kết ảnh, xóa điểm, gỡ đầu ra, đổi hình, đổi phạm vi hoặc chuyển nguồn OSM đi qua hộp thoại xem trước. Bản nháp bị bỏ hẳn không khôi phục được bằng cơ chế này.

| API dưới `/api/order-drafts/{id}` | Hành vi |
|---|---|
| POST `changes/preview` | Nhận version, operation CHANGE, body V2 và convertId nếu có. Kiểm tra phạm vi, nguồn hình, ảnh và quy tắc dịch vụ. Trả chênh lệch, trường văn bản thay đổi, cảnh báo, canApply và confirmation. Không ghi dữ liệu. |
| POST `changes/apply` | Gửi lại cùng đề xuất, confirmation và operationId UUID. Khóa nháp, tính lại kết quả, kiểm tra phiên bản và ghi trong một giao dịch. Gửi lại cùng yêu cầu gần nhất khi version kết quả vẫn hiện hành trả lại bản đã lưu. |
| GET `recovery` | Trả chênh lệch so với bản đang lưu, hạn và cờ editedSince khi đã sửa tiếp. Không có điểm hợp lệ thì không trả nội dung khôi phục. |
| POST `changes/apply` với RESTORE | Gửi version hiện tại, confirmation từ recovery và operationId mới. BE chỉ dùng body đã lưu trên server. Kiểm tra lại cấu hình và liên kết tệp rồi tăng version. Điểm được dùng một lần. |

M03b dùng `add_draft_recovery.sql` sau M03a. `order_draft_recovery_points` lưu một bản trước thay đổi, tối đa 24 giờ và không vượt hạn nháp tại thời điểm tạo. Các nguồn hình gốc bất biến được giữ tại bảng P2, thời điểm chuyển OSM được lưu riêng trong điểm khôi phục. `order_draft_recovery_files` giữ tệp bằng khóa ngoại. Job dọn ảnh loại điểm hết hạn và bỏ qua tệp còn được giữ. `order_draft_change_receipts` chỉ lưu mã và dấu vết của lần áp dụng gần nhất, không nhân bản nội dung. Dùng `verify_draft_recovery.sql` để đối chiếu phiên bản, hạn và tập ảnh. Tắt ghi khi cần tạm dừng, giữ nguyên các bảng.

## P3-07 · Thao tác hàng loạt trong nháp dịch vụ

Chỉ mở khi nháp V2 đang ở bước SERVICES, có nhiều đối tượng, được phép ghi và Admin bật allowBulk. Chọn theo bộ lọc giữ các đích đang ẩn. Xem tổng hợp theo ma trận trên desktop hoặc danh sách trên mobile để trở lại từng đối tượng.

Gửi version, operation = BULK và bulk đến POST changes/preview. Trong bulk, targets là danh sách UUID đích, selections gồm source (CATALOG hoặc CUSTOM) và id dịch vụ hoặc yêu cầu riêng. Mỗi lý do trong explanations gắn với objectId, serviceId và otherServiceId nếu có cặp. Không gửi toàn bộ body. BE dựng lại từ nháp của Customer.

- ADD bỏ qua lượt đã có. REMOVE cho phép lưu nháp dở sau khi gỡ lượt cuối.
- REPLACE giữ yêu cầu riêng trừ khi chọn replaceCustom. Giữ nguyên nội dung của các lượt được giữ lại.
- COPY dùng sourceObjectId ngoài tập đích. Lượt mới dùng đầu ra và lựa chọn tư vấn của nguồn. Không sao chép POI, ảnh riêng, ghi chú, lý do hoặc các trường mô tả riêng từng lượt. Các đích dùng chung một yêu cầu Khác vẫn cùng tham chiếu nội dung và ảnh cấp yêu cầu.

Xem bulk.rows để xử lý needs và blocked theo đích. Khách có thể chọn lại tập hợp lệ và xem trước lần nữa. Không tự cắt theo hạn mức. Chỉ gửi changes/apply khi canApply, kèm cùng lệnh, confirmation và operationId mới. Dùng lại operationId khi thử lại cùng yêu cầu. Mọi thay đổi cùng thành công trong một transaction hoặc toàn bộ bị hủy.

Dùng lại JSONB V2 và M03b. Chạy verify_bulk_selections.sql cùng các kiểm tra M03b và verify_service_selections.sql. Không cần DDL mới.

## P3-08 · Chỉnh sửa phạm vi sau khi chọn dịch vụ

Customer có thể quay lại bước đối tượng từ SERVICES hoặc SERVICES_READY. Khi thay đổi khu vực, giữ các đối tượng để rà lại theo quy tắc P2. Không tự cắt hình. Việc đổi tên, đổi loại hoặc sửa hình tại chỗ giữ UUID. Đối tượng mới chưa có lượt dịch vụ.

Khi tách hoặc chuyển giữa WHOLE_AREA và đối tượng cụ thể, chọn một đích duy nhất hoặc gỡ từng lượt. Gửi đề xuất ở bước OBJECTS qua changes/preview rồi changes/apply với operation CHANGE, version, confirmation và operationId như P3-06. BE kiểm tra đối tượng nguồn đã rời phạm vi, đích là con mới có splitFrom hợp lệ hoặc thuộc chế độ mới. Không tạo thêm lượt trong lần phân bổ. Giữ applicationId, nội dung riêng, đầu ra, ảnh và điểm theo lượt. Đích mới cần nhập lại lý do. Gỡ liên kết cuối mới gỡ yêu cầu dùng chung. Xóa hết đối tượng để lại nháp OBJECTS rỗng.

PostGIS kiểm tra tọa độ theo ST_Covers. Điểm ở ranh chia có thể thuộc nhiều hình, người dùng chọn đích của lượt. Điểm cũ ngoài hình có thể lưu dở và phải sửa hoặc gỡ trước SERVICES_READY. Dịch vụ cũ bị ngừng hoặc không còn phù hợp được giữ để xử lý. Không cho chọn mới dịch vụ bị chặn. Hạn mức, quyền, phiên bản, nguồn OSM, quan hệ và điểm khôi phục dùng chung quy trình kiểm tra nháp.

Không đổi schema hay di chuyển dữ liệu cũ. Chạy verify_scope_allocation.sql sau các kiểm tra của P3-07 để đối chiếu nguồn hình và tính duy nhất của lượt, điểm trong mỗi phiên bản nháp.

## P3-09 · Lịch sử dịch vụ theo phiên bản phạm vi

M04 chạy add_scope_services.sql sau M03b khi bật đọc dịch vụ. Có thể chạy lại migration. Dữ liệu cũ giữ fingerprint_version 1. Chạy verify_order_scopes.sql và verify_scope_services.sql để kiểm tra head, đối tượng, lượt dịch vụ, yêu cầu, đầu ra, điểm và liên kết ảnh. Khi tắt ghi, giữ nguyên schema cùng các phiên bản đã tạo.

ScopeRepository.append nhận phạm vi V2 ở bước SERVICES_READY trong transaction nội bộ. Chỉ fixture kiểm thử dùng đường ghi mới. ScopeSubmission vẫn chặn gửi nháp V2. OrderScopeService chặn sửa vị trí V2 qua luồng cập nhật cũ. Chưa thay đổi dịch vụ chính của Order, báo giá, checklist thực thi hay thanh toán.

- fingerprint_version 2 so sánh nội dung do khách cung cấp với phiên bản hiện hành. Bỏ qua thay đổi thứ tự danh sách thuần hiển thị, khoảng trắng dư và nhãn danh mục. Thứ tự tọa độ hình và vị trí của điểm vẫn có ý nghĩa. Gửi lại cùng phạm vi trả về ID hiện hành.
- body giữ lựa chọn, lý do, yêu cầu riêng và ID tệp. serviceSnapshot.applications tra theo applicationId lưu thông tin dịch vụ, liên kết loại đối tượng, ngoại lệ đang áp dụng và đầu ra từ BE. Một file được bảo vệ một lần mỗi revision dù nhiều đích cùng dùng. Đọc ảnh qua đường dẫn references của đúng Order và revision.
- GET scope-revisions/{revision}/compare/{base} có thêm applications gồm added, removed, modified. Sửa yêu cầu chung đánh dấu các lượt dùng chung và đối tượng liên quan. ScopeHistory ở Customer và Manager lấy nhãn theo từng revision. Không gọi danh mục hiện tại để dựng lại lịch sử.

Fixture immutableServiceRevisions trong OrderDraftPostgresTest kiểm tra ba phiên bản, phân quyền, tệp dùng chung qua bộ lưu trữ mô phỏng, hoàn tác giao dịch lỗi và đối chiếu quan hệ với JSONB.

## P3-10 — Đọc hai mô hình đơn hàng

- M05a (`add_order_service_model.sql`) giữ `service_id` bắt buộc và mặc định `SINGLE_SERVICE`. Với Hibernate validate, chạy SQL trước khi khởi động. Runner PostgreSQL chạy độc lập với cờ mở trình tạo đơn.
- Danh sách và chi tiết trả thêm `serviceModel` và `serviceSummary`. Đơn cũ giữ ID, tên và các khoản tiền. Đơn Phase 2 có một đối tượng khi có phiên bản phạm vi. Đơn `OBJECT_SERVICES` đọc phiên bản hiện hành, đếm riêng số lượt, dịch vụ danh mục và yêu cầu riêng biệt. Dashboard tính một lần cho mỗi đơn. Số yêu cầu cần Manager xem xét chờ P3-11.
- Customer và Manager chỉ xem phạm vi và lịch sử của đơn theo đối tượng. Chưa mở gửi đơn V2. Bộ đọc cần các bảng M04 trước khi thử dữ liệu V2.
- Chỉ trên DB thử dùng một lần có tên khớp `odms%copy%`, đặt `SET odms.isolated_test='on'` trong phiên psql rồi chạy `sandbox_order_object_services.sql` và `src/test/resources/sql/verify_order_models_copy.sql`. Fixture cần một đơn cũ và tự rollback. M05b không nằm trong chuỗi khởi động. Chạy `verify_order_service_model.sql` trước và sau M05b.

## P3-11 — Manager xem cảnh báo theo phiên bản

- M06 chạy sau M04 khi bật đọc dịch vụ. Chỉ phiên bản V2 bất biến được phân tích. Mỗi vấn đề theo lượt hoặc đối tượng có khóa ngữ cảnh, trạng thái và dấu vết căn cứ. Chạy lại không đặt lại kết luận. Thông tin hình học và tình trạng ngừng cung cấp được tính khi đọc.
- Để thử trên bản sao, bật đọc lịch sử P2 hoặc wizard P2 cùng ODMS_OBJECT_SERVICES_READ_ENABLED và ODMS_OBJECT_SERVICES_REVIEW_ENABLED. Giữ SUBMIT_ENABLED tắt. Khi tắt review, màn hình lịch sử không gọi API nội bộ.
- GET /api/orders/{order}/scope-revisions/{revision}/review-issues áp dụng quyền MANAGER và canViewOrder. Số mở trên danh sách được lấy theo nhóm revision. Danh sách lọc cục bộ. Drawer và bản đồ dùng dữ liệu của phiên bản đang xem. Chỉ gợi ý tham khảo kết luận đã xử lý ở phiên bản liền trước khi căn cứ trùng khớp. Chưa có API cập nhật kết luận.
- Chạy verify_order_review_issues.sql sau migration. Trên bản sao M05b có đơn cũ, chạy src/test/resources/sql/verify_shared_review_copy.sql trong phiên thử cô lập để kiểm tra cùng một yêu cầu trên hai đối tượng. Kết quả mong đợi là một nhóm, hai lượt và sáu vấn đề dù tính hai lần. Fixture tự rollback.
