# RT-00 đến RT-03 · Kết quả kiểm thử realtime

## RT-00 · Đo trên bản sao PostgreSQL

Một Spring simple broker, một tab Chrome Customer mở chi tiết đơn với chuông thông báo. So sánh FE trước và sau với cùng hợp đồng BE có thêm trường. Mỗi ô là số lần trước → sau trong 1.100 ms kể từ lúc phát lệnh thử. Số kết nối STOMP đang mở của tab giảm từ 2 xuống 1.

| Kịch bản | MESSAGE đến tab | GET đơn | GET báo giá | GET thông báo |
|---|---:|---:|---:|---:|
| Giao dịch rollback | 0 → 0 | 0 → 0 | 0 → 0 | 0 → 0 |
| Hai sự kiện trùng của đơn khác cùng khách | 4 → 2 | 0 → 0 | 0 → 0 | 2 → 1 |
| Hai sự kiện trùng của đơn đang mở | 4 → 2 | 2 → 1 | 4 → 1 | 2 → 1 |
| Cập nhật hoàn cọc | 2 → 1 | 0 → 0 | 0 → 1 | 0 → 1 |
| 8 tín hiệu chung liên tiếp | 8 → 8 | 0 → 0 | 8 → 1 | 1 → 1 |

Hai lần chạy sau tối ưu bổ sung bốn kết nối STOMP quan sát độc lập trong Chrome, mỗi vai trò Customer khác, Manager, Staff, Admin một kết nối. Mỗi kết nối nhận 8 tín hiệu chung và 0 bản tin riêng. Chủ đơn nhận 5 bản tin riêng kể cả bản trùng. Thời gian từ frame đầu tới REST đầu tiên là 307–328 ms trong 8 mẫu. Một lượt chạy ghi nhận thêm 13 SELECT Hibernate gồm 4 theo cognito_sub, 7 theo user_id trên user_identities và 2 trên customer_profiles. Số này bao gồm mở trang, xác thực và phát sự kiện. Chưa có số SQL và độ trễ trước sửa để so sánh.

## Nguồn và phạm vi nhận

| Nguồn | Người nhận và màn hình | Đọc lại khi cần |
|---|---|---|
| QuoteApprovedEvent sau commit | Chủ đơn qua /user/queue/order-events, chuông và chi tiết đúng đơn | Đơn, báo giá, feed |
| RefundStatusChangedEvent sau commit | Chủ đơn, cùng queue, chuông và tài chính | Dữ liệu tài chính và feed |
| NotificationRefreshFilter, ghi HTTP và IPN theo điều kiện hiện hữu | /topic/notifications/refresh cho mọi tab đã đăng ký, gồm danh sách, lịch, điều phối, tài chính và bàn giao | Tải lại dữ liệu màn hình đang gắn theo quyền REST |
| Cập nhật nhiệm vụ và chất lượng ảnh | /user/queue/mission-events và /user/queue/image-quality-events theo người nhận hiện hành | Giữ cơ chế kiểm tra phiên bản và trạng thái xử lý khi kết nối lại |

NotificationFeedService tổng hợp theo vai trò. Customer nhận trạng thái đơn và kết quả, Manager nhận đơn, hành động và cảnh báo nhiệm vụ, Staff nhận phân công và cập nhật liên quan, Admin có danh sách rỗng. Thông báo báo giá và hoàn cọc trong bộ nhớ không bảo đảm tái tạo từ feed sau tải lại trang.

## RT-01 đến RT-03

- RT-01 giữ tên trường cũ, thêm schemaVersion 1 và eventId. FE kiểm tra phiên bản, thời điểm, ID và trạng thái hoàn cọc. Dữ liệu REST vẫn quyết định trạng thái nghiệp vụ.
- RT-02 dùng một client cho chuông, chi tiết đơn, nhiệm vụ và chất lượng ảnh trong tab. Giữ ID đọc/chưa đọc, phát lại tối đa 50 sự kiện đơn theo phiên.
- RT-03 gom tín hiệu 300 ms, dùng chung yêu cầu feed đồng thời theo tài khoản và phiên. Lọc theo đơn, danh sách vận hành bỏ qua sự kiện riêng. Khi đang đọc, các màn hình dùng useRealtimeReload giữ một lượt đọc bù. Khi tab hiện lại hoặc kết nối lại, đồng bộ qua REST.

## Chạy lại

1. Dùng bản sao có đơn và tài khoản đang hoạt động cho cả bốn vai trò, gồm ít nhất hai Customer có Cognito sub. Đặt RT03_URL dạng `jdbc:postgresql://127.0.0.1:<port>/rt03_copy_<digits>`, SPRING_DATASOURCE_USERNAME và SPRING_DATASOURCE_PASSWORD của bản sao. Dùng cấu hình test tách biệt, giá trị giả cho SPRING_AI_OPENAI_API_KEY và AWS. Bật SPRING_JPA_SHOW_SQL để đếm truy vấn.
2. Trong ondemandmonitoring chạy `mvnw.cmd "-Dtest=CustomerOrderNotificationListenerTest,NotificationRefreshFilterTest,MissionWorkspaceStompTest,RealtimeDevHarness" test`. Server chỉ nghe 127.0.0.1 cổng 18242, tắt DDL và dùng kết nối chỉ đọc. RealtimeDevHarness dùng cấu hình test của AccountSettingsDevHarness.
3. Đặt RT03_FIXTURES trỏ tới thư mục mới trong TEMP có tên bắt đầu bằng rt03live chứa fixtures và observers. Đặt PW_CHROMIUM_PATH nếu dùng Chrome cài sẵn. Trong FE chạy `npx playwright test --config playwright.realtime.config.ts`. Sau khi chạy, tạo tệp trống `done` trong đúng thư mục trên để kết thúc Maven.

E2E dùng Chrome, Spring STOMP thật, giao dịch chỉ đọc, sự kiện thử và tra cứu danh tính thật trên bản sao. JWT dùng bộ giải mã test. Playwright cho /api/users/me đi qua và mô phỏng REST nghiệp vụ để đếm lượt gọi. Không phát hành báo giá, chuyển tiền hay tạo Mission thật. Các kết quả không đại diện tải production nhiều instance. Giữ broadcast đến khi triển khai bước tiếp theo trong [kế hoạch](realtime-optimization-plan.vi.md).
