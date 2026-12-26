# RT-04 · Định tuyến sự kiện riêng sau commit

RT-04 áp dụng cho hai nguồn đã có là QuoteApprovedEvent và RefundStatusChangedEvent. Các nhóm nghiệp vụ khác sẽ chuyển theo [lộ trình RT-05 đến RT-10](realtime-optimization-plan.vi.md). Giữ nguyên topic refresh chung, queue Mission, queue kiểm tra ảnh, phân quyền REST và JWT stateless.

## Cách vận hành

1. Listener đăng ký đồng bộ trong giao dịch Spring hiện hành. Các sự kiện giống nhau trong cùng giao dịch được gom lại. Chỉ gửi sau commit, bỏ qua khi không có giao dịch hoặc rollback.
2. WorkRecipients đọc lại chủ đơn, trạng thái tài khoản và vai trò Customer. Loại Cognito sub trống hoặc liên kết với nhiều tài khoản. Mọi chế độ đều chặn người nhận không còn hợp lệ. MissionWorkspaceNotifier cũng áp dụng điều kiện active cho người từng xem.
3. WorkEventSender chọn một queue cho từng subject. Nếu bất kỳ phiên nào chưa đăng ký queue mới, tất cả phiên của subject tiếp tục nhận qua queue cũ. Lỗi tra cứu hoặc broker chỉ được ghi nhận sau commit. Không thử lại thao tác nghiệp vụ.
4. FE giữ một kết nối STOMP, đọc cả hai queue qua parser hiện có và khử trùng theo eventId. Quyền đọc dữ liệu chi tiết vẫn do API kiểm tra.

## Cấu hình và quay lui

| Biến | Mặc định | Phạm vi |
|---|---|---|
| APP_REALTIME_QUOTES | LEGACY | Báo giá |
| APP_REALTIME_REFUNDS | LEGACY | Hoàn cọc |
| VITE_REALTIME_WORK_EVENTS | false | Đăng ký thêm /user/queue/work-events khi build FE |

- LEGACY dùng /user/queue/order-events. SHADOW giữ đường cũ và ghi số danh tính đủ điều kiện, số bị loại. LIVE dùng queue mới khi các phiên đều hỗ trợ.
- Cập nhật allowlist BE trên mọi instance trước khi bật FE. Chạy SHADOW, kiểm tra chênh lệch rồi bật LIVE từng nhóm. Cấu hình BE có hiệu lực sau khi khởi động lại. Khi quay lui, đưa BE về LEGACY, tắt cờ FE rồi mới cân nhắc gỡ allowlist khi các phiên mới đã đóng.
- Việc chọn queue dựa trên registry của simple broker tại instance hiện tại. Chưa giải quyết chuyển tiếp giữa các instance hoặc đảm bảo giao nhận bền vững.

## Kiểm thử

Dùng quy trình [RT-00 đến RT-03](realtime-rt00-03.vi.md) với hai đơn của cùng khách hàng và bốn tài khoản quan sát. Bổ sung WorkEventSenderTest và MissionWorkspaceSecurityTest vào danh sách Maven. Đặt hai cờ BE cùng chế độ trong bảng. Hai biến RT04 bên dưới chỉ dành cho Playwright.

| BE | RT04_CLIENT | RT04_EXPECT_WORK | Bản tin riêng qua queue cũ | Kết quả |
|---|---|---:|---:|---|
| SHADOW | true | 0 | 3 | Đạt |
| LIVE | true | 3 | 0 | Đạt |
| LIVE | false | 0 | 3 | Đạt |

Mỗi lượt dùng Chrome, một tab Customer và bốn kết nối quan sát. Không có bản tin riêng đến tài khoản khác. Không có bản tin khi rollback hoặc khi customerId không khớp chủ đơn. Hai lần phát cùng báo giá trong một giao dịch tạo một frame, một lần đọc báo giá và một lần đọc chi tiết đúng đơn. Tám tín hiệu chung vẫn được gom thành một lần đọc báo giá và một lần đọc feed.

Đã chạy trên bản sao PostgreSQL chỉ đọc với Spring STOMP thật. Sự kiện do bộ thử phát, JWT giải mã bằng cấu hình test. REST nghiệp vụ được mô phỏng để đếm lượt gọi. Kiểm tra trạng thái active bằng truy vấn CTE trên bản sao. Lỗi broker và nhiều phiên cũ/mới cùng subject được kiểm tra bằng unit test. Chưa chạy giao dịch thanh toán thật hay triển khai production.
