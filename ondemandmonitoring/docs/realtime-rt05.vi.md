# RT-05 · Realtime cho đơn hàng và báo giá

## Phạm vi

Các tín hiệu dưới đây đi qua `/user/queue/work-events` sau commit. Mỗi tín hiệu chỉ chứa phiên bản, mã sự kiện, loại thay đổi, mã đơn và thời điểm. FE đọc lại dữ liệu theo quyền REST, không thêm một bản sao vào chuông. Báo giá phát hành vẫn dùng QUOTE_APPROVED có quoteId cho Customer.

| Thao tác | Tín hiệu | Người nhận |
|---|---|---|
| Tạo đơn, sửa đơn hoặc checklist | ORDER_SUBMITTED, ORDER_UPDATED | Manager |
| Tiếp nhận, duyệt, từ chối, hủy | ORDER_STATUS_CHANGED | Chủ đơn và Manager |
| Yêu cầu bổ sung | INFORMATION_REQUESTED | Chủ đơn và Manager |
| Gửi bổ sung qua phản hồi, sửa thông tin hoặc checklist | INFORMATION_SUBMITTED | Manager |
| Phát hành báo giá | QUOTE_PUBLISHED | Manager |
| Chấp nhận báo giá và phát sinh hóa đơn | QUOTE_ACCEPTED | Chủ đơn và Manager |

Nhánh hiện tại dùng `review_by` để ghi người duyệt. Khi chưa có Manager đang hoạt động ở trường này, nhóm Manager đang hoạt động nhận tín hiệu. Đây là quy tắc định tuyến, không thay đổi quyền xem, không thêm bước phân công hoặc chuyển giao. Loại tài khoản và vai trò không hoạt động, Cognito sub trống hoặc có liên kết chéo. Không gửi nội dung giá nháp.

FE cập nhật danh sách, số đơn chờ và chi tiết theo mã đơn. Huy hiệu báo giá được ghi nhận theo quoteId khi mở tài chính. Giữ điều hướng cũ. Trang chi tiết hoãn tải lại từ WebSocket khi đang chỉnh sửa và bỏ yêu cầu chờ nếu chuyển đơn. Topic chung còn hoạt động theo kế hoạch RT-10.

## Cấu hình

- `APP_REALTIME_ORDERS=LEGACY` là mặc định. `SHADOW` chỉ đếm đối tượng đủ điều kiện cho tín hiệu mới. `LIVE` bật phát.
- Giữ các cờ báo giá và hoàn cọc độc lập theo [RT-04](realtime-rt04.vi.md). FE mới dùng `VITE_REALTIME_WORK_EVENTS=true` sau khi BE đã hỗ trợ queue. Quay lui bằng cách đưa cờ đơn hàng về LEGACY và khởi động lại BE.

## Kiểm thử

Chạy [bộ thử realtime](realtime-rt00-03.vi.md) với hai đơn cùng Customer và cùng người duyệt đang hoạt động. Đặt APP_REALTIME_ORDERS, APP_REALTIME_QUOTES và APP_REALTIME_REFUNDS thành LIVE trên BE thử nghiệm. Đặt RT05_ORDERS=true, RT04_CLIENT=true và RT04_EXPECT_WORK=6 cho Playwright.

- 103 kiểm thử BE, 218 kiểm thử FE đạt. TypeScript và ESLint các tệp đã kiểm tra đều đạt.
- Chrome mở chi tiết Customer, danh sách Manager và bốn kết nối quan sát. Qua 12 kịch bản, chủ đơn nhận 6 frame riêng, Manager quan sát nhận 8. Customer khác, Admin và Staff nhận 0 frame riêng. Rollback và báo giá sai chủ đơn không phát bản tin.
- Manager đọc danh sách chờ một lần cho mỗi đợt cập nhật liên quan. Báo giá đơn khác không tải lại chi tiết đang mở. Huy hiệu không tự chuyển tab và biến mất khi mở tài chính.
- Truy vấn CTE trên bản sao xác nhận 1 Manager khi có người duyệt và 4 khi giả lập chưa có người duyệt. Không sửa dữ liệu để tạo trạng thái này.

Spring STOMP, transaction, truy vấn quyền và hai màn hình Chrome chạy thật trên môi trường tạm. Bộ thử phát sự kiện trong giao dịch chỉ đọc, dùng JWT thử nghiệm và mô phỏng REST nghiệp vụ để đếm số lần gọi. Chưa kiểm thử toàn bộ chuỗi ghi đơn, duyệt và thanh toán qua REST thật. Không thay đổi cấu hình triển khai hay dữ liệu demo.
