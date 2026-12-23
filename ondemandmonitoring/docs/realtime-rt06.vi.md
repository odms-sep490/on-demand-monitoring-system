# RT-06 · Thanh toán và hoàn cọc

## Phạm vi

- Khi tạo giao dịch, cập nhật kết quả IPN hoặc đối soát, thay đổi mốc thanh toán Mission hay hết hạn thương mại, BE gom PAYMENT_CHANGED theo đơn và hóa đơn trong giao dịch. Sau commit, kiểm tra hóa đơn thuộc đơn trước khi gửi đến Customer và Manager theo quy tắc RT-05.
- Hoàn cọc giữ nguyên DEPOSIT_REFUND_STATUS_CHANGED cho Customer. Manager nhận REFUND_CHANGED theo mã đơn. Không gửi số tiền, mã giao dịch ngân hàng hoặc ghi chú qua tín hiệu mới.
- FE tải lại REST cho đơn, tài chính, điều kiện lập Mission, bàn giao và hoàn cọc tương ứng. Socket không quyết định trạng thái đã thu tiền.
- Trang kết quả dùng POST refresh để đối soát khi mở hoặc khi nhấn kiểm tra lại. Với PENDING hoặc PROCESSING, GET theo mã giao dịch khi có tín hiệu đúng hóa đơn. Khi mất kết nối, người dùng vẫn có thể kiểm tra thủ công.

## Bật thử và quay lui

Giữ cấu hình [RT-05](realtime-rt05.vi.md). FE cần VITE_REALTIME_WORK_EVENTS=true để nhận tín hiệu mới. BE dùng APP_REALTIME_PAYMENTS với LEGACY mặc định, SHADOW để kiểm tra số người nhận và LIVE để phát. Chuyển về LEGACY để ngừng phát tín hiệu mới. Không có polling dự phòng. Không có migration.

## Kiểm thử

Chạy theo RT-05 trên bản sao cục bộ có hóa đơn và giao dịch SUCCESS của đơn được chọn. Bật APP_REALTIME_PAYMENTS=LIVE. Với Playwright thêm RT06_PAYMENTS=true và đặt RT04_EXPECT_WORK=7. RealtimeDevHarness chạy với datasource chỉ đọc. Máy chủ thử dùng JWT giả lập, cổng thanh toán giả lập và không gửi yêu cầu đến VNPAY.

- Kiểm tra Customer và Manager khi có thanh toán và hoàn cọc. Lặp cùng tín hiệu trong một transaction chỉ nhận một lần. Rollback và hóa đơn không hợp lệ không tạo frame hoặc lượt đọc đơn.
- Màn hình kết quả mô phỏng phản hồi POST đang chờ rồi đọc GET thật từ Spring và PostgreSQL. Khi chặn WebSocket, kiểm tra không tự gọi GET và nhấn kiểm tra lại bằng POST giả lập. Các API chi tiết đơn và danh sách trong bài đo số lần tải vẫn được mô phỏng.
- PaymentAfterCommitPostgresTest dùng DB kiểm thử riêng cho ghi sổ, rollback, giao dịch bàn giao và phát lại callback. Không dùng DB demo cho bài thử ghi.
