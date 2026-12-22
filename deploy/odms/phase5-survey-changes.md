# P5-13 · Thay đổi lịch và xử lý sự cố khảo sát

## Phạm vi

Triển khai sau P5-12 bằng manifest `phase5_order_foundation.sql`. Dùng lại các cờ của [lịch khảo sát](phase5-survey-planning.md). Không áp dụng riêng file thay đổi lịch trên schema cũ. Hai chỉ mục riêng giới hạn mỗi hồ sơ còn tối đa một lịch đã chốt và một đề xuất mở. Khi quay lui ứng dụng cần tắt cờ appointment trước vì phiên bản cũ chỉ hiểu một lịch hoạt động. Giữ nguyên dữ liệu, xử lý các đề xuất còn mở trước khi bật lại phiên bản cũ.

## Quy tắc thao tác

Customer chủ đơn và Manager được giao mở cùng lịch từ chi tiết đơn hoặc hàng chờ. Giờ hiển thị theo Việt Nam. Mỗi yêu cầu POST `/api/order-surveys/{id}/calendar` dùng đúng caseId, workflowVersion và operation. Chỉ dùng lại operation khi gửi lại cùng nội dung. Sau xung đột, tải lại lịch để xem dữ liệu mới.

| Thao tác | Người thực hiện | Điều kiện và kết quả |
|---|---|---|
| RESCHEDULE | Hai bên | Trước giờ hẹn và trước lúc khởi hành. Ghi lý do chia sẻ, 1–3 khung giờ, hạn phản hồi không muộn hơn giờ cũ và giờ đầu tiên đề xuất. |
| CONFIRM, COUNTER | Bên nhận | Xác nhận một khung hoặc phản đề. Lịch cũ còn hiệu lực đến khi xác nhận thành công. Phản đề giữ liên kết tới lịch gốc. |
| WITHDRAW, DECLINE | Người đề xuất rút, người nhận từ chối | Ghi lý do. Chỉ đóng đề xuất. |
| CANCEL | Hai bên | Ghi lý do, hủy đúng lịch đã chốt và đóng đề xuất thay thế. Cho phép trước giờ hẹn, hoặc khi đang di chuyển trước giờ kết thúc và chưa bắt đầu khảo sát. Order giữ nguyên giai đoạn. |
| DEPART, START | Manager | Ghi giờ máy chủ. Khi khởi hành hoặc bắt đầu, dừng đề xuất đổi giờ đang chờ. START áp dụng trong khung giờ đã xác nhận. |
| NO_SHOW | Hai bên | Chỉ khi đã đến giờ và chưa bắt đầu. Lý do hiển thị cho hai bên. |
| INACCESSIBLE | Manager | Đã khởi hành hoặc đã đến giờ. Lưu lý do và có thể hẹn lại. |
| PARTIAL | Manager | Sau START, chọn các dịch vụ đã thực hiện, giữ ít nhất một mục chưa thực hiện. Tiến độ theo application_id, dùng cho lần hẹn bổ sung. Chưa phải kết quả nghiệm thu. |

Khi có đề xuất đổi giờ, trường appointment trỏ tới đề xuất cho CONFIRM, COUNTER, WITHDRAW và DECLINE. Với các thao tác thực địa hoặc hủy lịch, trường này trỏ tới booking.id của lịch đã chốt. Sau khi đóng lịch, Manager dùng PROPOSE để hẹn bổ sung. Hệ thống liên kết lần hẹn mới với lịch trước và giữ các mục đã thực hiện. Đánh giá khu vực hết hạn chặn tạo lịch hoặc bắt đầu khảo sát mới, vẫn cho phép kết thúc xử lý sự cố hoặc hủy.

## Lưu trữ và thông báo

- Lịch đã chốt giữ dấu xác nhận và schedule_id kể cả khi kết thúc. Chỉ coi lịch CONFIRMED có closed_at rỗng là đang hiệu lực. Lịch sử lưu outcome, người thao tác, lý do và mốc thực tế. Lịch chưa diễn ra được hủy. Lịch đã diễn ra giữ khoảng thời gian đã sử dụng, kèm mốc thực tế riêng.
- Job quét tối đa 100 đề xuất hết hạn mỗi lượt, mặc định 60 giây, cấu hình bằng `odms.order-v2.survey-expiry-ms`. Kiểm tra hạn tại lúc ghi hoạt động ngay cả giữa các lần quét. Không thay đổi lịch đã chốt khi đề xuất hết hạn.
- Hàng đợi ưu tiên đổi lịch, hủy, khởi hành và sự cố. Chỉ dừng lời nhắc và yêu cầu phản hồi chưa phát của đúng lịch. Lịch sử đã phát vẫn được giữ. Bật notification theo P5-04 để xử lý hàng đợi. Lập lịch gửi nhắc hạn mới thuộc P5-26.

## Kiểm thử

Chạy `deploy/odms/verify_phase5.py` theo P5-01. Kịch bản giao dịch kiểm tra lịch cũ, hết hạn, rút, từ chối, chốt lịch mới, hủy, không sửa nhầm lịch khác, thông báo và tiến độ khảo sát. Dùng `SurveyCalendar.test.tsx` để kiểm tra vai trò, lý do, xác nhận và chọn mục hoàn thành.
