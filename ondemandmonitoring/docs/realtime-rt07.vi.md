# RT-07 · Lịch Mission, phân công và thiết bị

## Phạm vi

- Tái sử dụng /user/queue/mission-events. Sau commit, một Mission có tối đa một bản tin cho mỗi người nhận trong cùng giao dịch. planning.kinds tập hợp MISSION_CREATED, PLANNING_CHANGED, ASSIGNMENT_CHANGED, SCHEDULE_CHANGED, DEVICE_CHANGED. Thao tác ghi bằng Hibernate đi qua MissionWorkspaceWriteListener. SQL trực tiếp không tự kích hoạt listener.
- Manager và Admin nhận mã đơn và khoảng lịch trước/sau để tải lại REST. Staff hiện được phân công chỉ nhận loại thay đổi, mã Mission và nhóm workspace. Khi mất phân công cuối cùng, Staff nhận REMOVED với permissions, không kèm mã đơn hay thời gian. Bản ghi lịch sử không tiếp tục cấp quyền nhận sự kiện. Customer không nhận kênh nội bộ.
- FE gom thay đổi trong 300 ms. Lịch ngày/tuần xét cả ngày cũ và mới, chỉ đọc lại khi chuyển khoảng xem nếu đã bỏ qua sự kiện ngoài khoảng. Lịch nhân sự, điều phối thiết bị, danh sách, thanh điều hướng và việc của Staff tải lại theo tín hiệu. Trang lập kế hoạch đối chiếu mã đơn. Thay đổi media đơn thuần không kích hoạt tải danh sách Mission. Giữ cơ chế đồng bộ lại khi kết nối lại hoặc quay về tab.
- Không đổi schema. Không thay luồng upload, phê duyệt hay topic thông báo chung.

## Triển khai và quay lui

1. BE APP_REALTIME_PLANNING mặc định LEGACY. SHADOW chạy truy vấn người nhận mới để đối chiếu số lượng ở log debug, vẫn gửi theo cách cũ. LIVE bật truy vấn theo phân công hiện hành và dữ liệu planning.
2. Chỉ bật VITE_REALTIME_PLANNING=true sau khi BE đã LIVE. Cần build hoặc khởi động lại Vite khi đổi biến.
3. Quay lui FE trước bằng cách tắt cờ, rồi chuyển BE về LEGACY. Không cần phục hồi DB.

## Kiểm thử

Chạy theo [RT-06](realtime-rt06.vi.md) với DB PostgreSQL dùng một lần trên loopback, tên rt03_copy_ kèm số, tài khoản rt07. Chỉ bật RT07_WRITE_COPY=true trong RealtimeDevHarness trên bản sao riêng. Thêm APP_REALTIME_PLANNING=LIVE cho BE và RT07_PLANNING=true cho Playwright. Fixture cần Mission READY có lịch, thiết bị, Staff hiện tại chưa được giải phóng (is_current=true, released_at trống) và một Staff khác chưa được phân công. Tạo bản sao mới cho mỗi lượt thử ghi.

Máy chủ QA dùng Hibernate để đổi lịch, chuyển nhân sự, cập nhật yêu cầu thay thiết bị và rollback. Sự kiện media được kích hoạt trực tiếp qua MissionWorkspaceEvents. Chrome kết nối STOMP thật. Dùng phản hồi giả lập cho các danh sách để đếm lượt gọi. Giữ nguyên nội dung và quyền truy cập REST, kể cả danh sách lịch sử. Không gọi dịch vụ bay hay thanh toán ngoài.
