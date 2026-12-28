# P4-05 · Bằng chứng dự kiến cho checklist

## Quy tắc dữ liệu

Giữ schema P4-03 và thêm trường tùy chọn `groups` vào JSONB `service_checklist_object_rules.policy`. Quy tắc cũ hoặc danh sách trống tạo nhóm MAIN từ count, seconds và loại media của định nghĩa. Khi có nhóm, danh sách này là đặc tả đầy đủ cho bước xem trước. Count và seconds cấp quy tắc vẫn phục vụ cấu hình cũ, không cộng thêm vào số lượng của nhóm.

Mỗi nhóm có key, media, khoảng images/videos/seconds phù hợp, angle, angles, perPoint, sharePoints, continuous và segmentSeconds. Khoảng số lượng có min, standard và max. Media nhận IMAGE, VIDEO, IMAGE_AND_VIDEO hoặc IMAGE_OR_VIDEO. Trường hợp cuối cần chọn cụ thể trước khi chốt. Thời lượng tính bằng giây mỗi clip. segmentSeconds là thời lượng tối thiểu của đoạn minh chứng nằm trong clip, không cộng thêm lần nữa.

- Trong cùng công việc, các nguồn đã chọn cùng key dùng chung tệp. Lấy min cao nhất, max thấp nhất, mặc định cao nhất giới hạn trong khoảng cho phép. Khoảng rỗng phát sinh xung đột. Các key khác nhau yêu cầu tệp riêng.
- FREE không ấn định góc. SUGGESTED cho lựa chọn. REQUIRED lấy hợp các góc bắt buộc. Mỗi góc ảnh đã chọn cần ít nhất một ảnh. Thiếu góc bắt buộc vẫn báo lỗi dù số ảnh đủ.
- perPoint áp dụng cho các focus point V2 của nguồn. Khi mọi nguồn yêu cầu điểm đều cho phép chia sẻ, lấy số lớn nhất trên các điểm. Nếu cần ảnh riêng, cộng số ảnh từng điểm. Số ảnh của điểm là tập con của nhóm. Với 4 ảnh tổng quan và 3 ảnh tại một điểm, tối thiểu là 4. Hai điểm cần 3 ảnh riêng mỗi điểm cho ra 6. Hai nhóm tổng quan và chi tiết mỗi nhóm 4 cho ra 8.

## API và kiểm chứng

Giữ API xem trước P4-04. Mỗi công việc gửi danh sách chỉnh sửa `evidence` trên một nguồn đang chọn. Mỗi dòng gửi key và các trường muốn chỉnh trong media, images, videos, seconds, angles. Backend đọc giới hạn từ quy tắc phát hành. Response có evidence theo task, tổng theo objects và order. Từng nhóm giữ ruleIds và các mã cảnh báo. Các tổng là số yêu cầu dự kiến, chưa thể hiện số đã thanh toán hoặc số thực bàn giao.

Dùng API cấu hình của Admin để phát hành đặc tả nhiều nhóm. Màn hình Admin hiện có chỉ chỉnh cấu hình cơ bản. Xem mẫu JSON trong src/test/resources/sql/test_phase4_evidence.sql. Chạy script bằng psql trên odms_p2_copy đã nâng cấp P4-03 sau khi SET odms.isolated_test='on' trong cùng phiên. Script dùng bảng tạm và rollback. ChecklistCatalogPostgresTest kiểm tra cả đường phát hành, đọc lại và chỉnh số ảnh.

Màn hình Customer dùng dữ liệu tạm của phiên xem trước. Lưu nháp V3 thuộc P4-06. Không sửa số lượng bàn giao hiện hành, không ghi vào Order, không thay đổi giá. Việc kiểm tra tệp thực tế, thời lượng ghi hình thực và góc chụp khi bàn giao thuộc luồng nghiệm thu.
