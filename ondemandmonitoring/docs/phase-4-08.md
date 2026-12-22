# P4-08 · Yêu cầu riêng và tư vấn

## Customer

Mở nháp V3 sau bước dịch vụ. Chọn **Công việc riêng** nếu cần một hạng mục nghiệm thu mới, hoặc **Nhờ tư vấn** để đặt câu hỏi. Ghi chú và tùy chỉnh số lượng của việc đã có vẫn nằm trong chi tiết checklist. Dịch vụ Khác giữ nguyên nguồn ở bước dịch vụ và có thể làm đích cho công việc mới.

Mỗi yêu cầu có một bản gốc. Chọn tối đa một đích trên mỗi đối tượng, có thể áp dụng cùng yêu cầu cho nhiều đối tượng. Công việc phải gắn với đối tượng hoặc lượt dịch vụ. Tư vấn có thể cho toàn đơn hoặc gắn với đối tượng, dịch vụ, checklist, nhóm bằng chứng hay điểm đã có trên dịch vụ. Sửa yêu cầu cập nhật bản gốc dùng chung. Gỡ áp dụng cho mọi đích sau khi xác nhận.

Tên 5–150 ký tự, mô tả 10–2.000 ký tự, kết quả tối đa 1.000 ký tự. Số ảnh, video và giây/video có thể để trống. Nếu đã ghi thời lượng nhưng chưa biết số video, chọn tư vấn số video. Các số này là mong muốn, chưa tính vào bằng chứng đã thống nhất. Việc riêng chưa được chuẩn hóa không thay thế việc bắt buộc.

## API và dữ liệu

Giữ các cờ P4-06. FE chỉ mở form khi phản hồi nháp có `requestSchema=1`. POST xem trước và PUT lưu dùng chung trường `requests` cùng phiên bản, mã thao tác và xác nhận. Bỏ qua trường này giữ nguyên yêu cầu trước đó, gửi mảng rỗng để xóa hết. Khi cả hai tab sửa yêu cầu, không tự gộp đè.

Tái sử dụng `order_drafts.body` JSONB, giới hạn 2 MiB, receipt và điểm khôi phục. Không cần DDL mới. `checklistRequests[]` lưu `original` kèm `reviewStatus` và `adviceStatus` do BE xác định. Mỗi bản gốc mang `requestId`, `kind`, nội dung, mức ưu tiên, số lượng nullable, `adviceFields` và `targets[]`. BE xác thực từng đích theo nháp đang mở. Mỗi lượt WORK tính vào giới hạn công việc riêng 10/đối tượng, 30/đơn và tổng công việc. Cảnh báo từ 5/đối tượng hoặc 20/đơn. Giới hạn kỹ thuật 60 yêu cầu gốc gồm cả tư vấn.

Khi chuyển snapshot tại P4-13, giữ một bản gốc theo revision và requestId. Ánh xạ từng target qua objectId, applicationId, code, groupKey hoặc pointId trong cùng phạm vi. WORK chờ xem xét (PENDING), yêu cầu tư vấn có trạng thái REQUESTED độc lập. Không sinh checklist giả có số lượng bằng 0. Phần Manager xử lý và chuẩn hóa thuộc P4-14.
