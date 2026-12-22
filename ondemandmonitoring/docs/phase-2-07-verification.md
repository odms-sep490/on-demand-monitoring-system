# P2-07 · Kiểm chứng đối tượng giám sát, 18/12/2026

**Quyết định giữ mặc định tắt.** Chỉ bật để thử nghiệm có kiểm soát. Luồng gửi thực hiện tại hỗ trợ một đối tượng với một dịch vụ. Nhiều đối tượng được thử ở nháp và kho phiên bản. Chờ tích hợp dịch vụ, checklist và báo giá ở Phase 3–5 trước khi cho gửi thật nhiều đối tượng.

## Phạm vi và cách chạy

- Windows, Ryzen 7 5800H, RAM 16 GB, JDK 24 (biên dịch release 21), PostgreSQL/PostGIS Docker cục bộ. Mã chạy từ bản sao hai checkout không có tệp .env. Dùng DB tạm riêng, tài khoản giả lập trong test, kho ảnh giả lập và fixture FPT HCM. Không gọi Overpass, Cognito hay S3 thật trong ca P2.
- Nâng cấp bản sao bằng sáu script trong [hướng dẫn](monitoring-object-catalog.md), chạy hai lần. Chạy verify_current_schema.sql và verify_order_scopes.sql bằng psql với ON_ERROR_STOP=1 trên DB đã cài P2. Script thứ hai chỉ đọc, dành riêng cho P2. Không yêu cầu đơn cũ có snapshot. Kiểm tra bằng tình huống cố tình trỏ về V1 khi đã có V3.
- Trong ondemandmonitoring, đặt ODMS_TEST_JDBC_URL, ODMS_TEST_DB_USER và ODMS_TEST_DB_PASSWORD cho DB tạm theo hướng dẫn. Chạy `mvnw.cmd "-Dtest=OrderDraftPostgresTest,ObjectCatalogGateTest,ObjectCatalogPostgresTest,OverpassClientTest" test`. Các test dựng và dọn schema ngẫu nhiên riêng, không ghi vào bảng nghiệp vụ được sao chép. Kết quả 26/26 trên bản sao và 26/26 trên DB trống.
- FE dùng `npx playwright test -c playwright.phase2.config.ts` cho cả P2_ROLLBACK=0 và P2_ROLLBACK=1 trong hai lượt riêng. Cần Chrome qua PW_CHROMIUM_PATH hoặc Chromium của Playwright. Cổng mặc định 5297. Dùng SPA thật với phản hồi API giả lập, chặn yêu cầu ngoài origin. Đây là kiểm thử giao diện tách biệt với test tích hợp BE và DB.
- Đối chiếu số dòng và băm toàn bộ nội dung theo từng bảng. Khớp 13 orders, 11 missions, 25 order_checklist_items, 11 quotes, 19 quote_items, 11 invoices, 11 payments, 11 order_contracts, 11 order_deliveries, 13 order_execution_plans và 14 users. Không backfill đơn cũ.

## Đo hiệu năng

Mỗi p95 là mẫu thứ 19 trong 20 lần sau sắp xếp. Không đặt ngưỡng thời gian tuyệt đối cho CI dùng chung.

| Dữ liệu trên bản sao | Lưu nháp | Kiểm tra | Đọc cache nóng | JSON (ký tự) |
|---|---:|---:|---:|---:|
| 1 tứ giác | 63,00 ms | 30,50 ms | 0,35 ms | 703 |
| 20 tứ giác | 83,12 ms | 33,73 ms | 0,32 ms | 8.656 |

BE đo trực tiếp service sau 3 vòng khởi động, gồm I/O DB. Heap JVM tại hai điểm lấy mẫu khoảng 54 MiB, không phải RAM đỉnh. Cache FPT nạp trước, 40/40 lượt đo đọc thành công, không gọi nhà cung cấp. Trên DB trống, log SQL xác nhận truy vấn diện tích chứa 20 tham số WKT trong cùng một lệnh thay vì 20 lần gọi. Các truy vấn khác của thao tác lưu vẫn được thực hiện.

| Chrome, 20 đối tượng và 190 cặp | Chọn | Hiện form | Lọc tên | Xác nhận 20 |
|---|---:|---:|---:|---:|
| Desktop 1440 × 960, Việt | 83,9 ms | 90,9 ms | 140,8 ms | 191 ms |
| Mobile 390 × 844, Anh | 73,6 ms | 79,6 ms | 141,8 ms | 186,2 ms |

Đo chọn và hiện form bằng một và hai khung hình sau click. Lọc trên cache của giao diện. Xác nhận đo đến lúc hiện màn hình xác nhận và mock nhận trạng thái READY. OSM ban đầu được làm chậm 1,6 giây riêng. Lượt trước khi tối ưu render bản đồ ghi nhận chọn trên mobile 116,5 ms khi máy bận. Tải nền khác nhau giữa các lượt. Số đo là tham khảo trên Chrome ở hai viewport, chưa đo thiết bị vật lý, mạng thực, thao tác bỏ chọn riêng hay mọi trường hợp hình phức tạp.

## Kiểm tra và khôi phục

- Playwright đạt 4/4 trường hợp. Kiểm tra mở nháp bằng Enter, chọn qua Space, nhãn truy cập, giới hạn, lọc, tải lại, không tràn ngang tài liệu và không gửi đơn nhiều đối tượng. Khi tắt cờ, cả hai viewport mở wizard cũ mà không gọi API mới.
- Trước khi tắt ghi mới, đặt ODMS_OBJECTS_SCOPE_READ_ENABLED=true. Build FE với VITE_ODMS_OBJECTS_WIZARD_ENABLED=false, sau đó tắt ODMS_OBJECTS_WIZARD_ENABLED ở BE. Giữ schema, nháp và file. Test khởi tạo lại Spring context kiểm tra không còn bean gửi mới và vẫn đọc được hai phiên bản. Đồng bộ bổ sung và xử lý ảnh của đơn đã gửi vẫn có thể chạy khi bật cờ đọc.
- Việc quay về phiên bản ứng dụng cũ cần bản tương thích có hỗ trợ đọc snapshot. Không triển khai rollback trên môi trường demo.

## Đối chiếu ma trận

| Ca | Bằng chứng đã chạy | Giới hạn |
|---|---|---|
| T01 | Khởi tạo trống, migration lặp, kiểm tra schema, đối chiếu đơn cũ | Thử bằng cờ tương thích, chưa dùng binary của release cũ |
| T02–T04 | ObjectCatalogPostgresTest, ObjectCatalogTab, OrderDraftPostgresTest, fixture FPT, ngưỡng và lỗ | Dữ liệu bản đồ tổng hợp |
| T05–T06 | GeometryEditor, ObjectDraftWizard, splitAndRecheckArea, thresholdsAndHoles, validatesOverlapAndRechecksSignatures, disconnectedPiecesAndHierarchy | Chưa tự động hóa mọi chuỗi Undo/Redo trên trình duyệt |
| T07–T08 | objectAndGeometryBudgetsPreserveLastGoodVersion, reducedLimitAndRequiredAnswers, reservationLimits, referenceLifecycle, ReferencePhotos | Quota đo trên byte ở repository, không chuyển 100 MiB qua mạng |
| T09 | OverpassClientTest, OsmPanel, offlineOsmLifecycle, staleCacheSurvivesProviderFailure, coalescesAndRejectsChangedAreas | Không tạo tải lên Overpass công cộng |
| T10–T12 | quotaAndExpiry, concurrentLastSlot, submitRetryRollbackHistoryAndAccess, multiObjectDiffAndFrozenLabels, referenceLifecycle | Mô phỏng cạnh tranh ở service và DB, không đồng bộ qua hai máy thật |
| T13 | Phân quyền nháp, ảnh và lịch sử ở BE, kiểm tra hiển thị FE theo vai trò bằng mock | Không đăng nhập từng vai trò trên server |
| T14 | CreateOrderFlow, OrderConversation, MiMi, OrderDetailPage, OrderReviewPage, ScopeHistory, Playwright | Kiểm tra mock UI và DB riêng, chưa mở trực tiếp từng đơn demo |
| T15 | Gửi đơn một đối tượng, lưu và so sánh ba phiên bản nhiều đối tượng, chặn gửi nhiều đối tượng | Chờ luồng thật Phase 3–5 |

Đây là đối chiếu phạm vi đã thử, chưa xác nhận mọi biến thể trong ma trận hoặc nghiệm thu phát hành.

## Hồi quy toàn dự án

- BE chạy clean verify trên bộ DB tạm của verify.py. Lượt đầu có 2.973 test đạt và một lỗi kết nối PostgreSQL (BindException trên Windows) ở OrderMissionQueryAuditPostgresTest. Chạy verify lại 5 lớp gồm lớp gặp lỗi và các lớp P2 trên mã cuối, đóng gói JAR thành công. Tổng hợp 344 báo cáo Surefire sau chạy lại đạt 2.974/2.974, không bỏ qua. Kiểm tra danh sách bắt buộc bằng check_reports đạt.
- FE Vitest với vmThreads đạt 3.510/3.516. Ba tệp gặp vấn đề với môi trường window, ReadableStream và chờ cập nhật UI. Chạy lại bằng pool mặc định một worker, 59 tệp đạt 738/738 gồm cả sáu ca trên. Kiểm tra cuối ObjectDraftWizard, OsmPanel và ScopeHistory đạt 9/9. Tổng hợp không còn lỗi hoặc test bỏ qua. Đây là kết quả sau chạy lại có chọn lọc ở cả hai repo.
- ESLint, TypeScript và Vite build đạt. Vite cảnh báo chunk trên 500 kB và eval trong lottie-web. Git diff --check ở FE cần nhận diện CRLF bằng core.whitespace=cr-at-eol cho ba tệp có thay đổi từ trước. Không đổi định dạng những tệp này.
