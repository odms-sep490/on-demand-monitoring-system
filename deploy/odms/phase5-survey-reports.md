# Biên bản và nháp phương án trước báo giá

Áp dụng manifest `phase5_order_foundation.sql` trên bản sao có PostGIS. Giữ cấu hình P5-12 và P5-13. BE đọc các cờ `odms.order-v2.enabled`, `review-enabled`, `survey-enabled`, `appointment-enabled`, `report-enabled`, `files-enabled` cùng tiền tố `odms.order-v2.` và điều kiện checklist theo đối tượng. FE dùng `VITE_ORDER_V2_REPORT_ENABLED=true` cùng màn hình tiếp nhận. Riêng nháp dùng `odms.order-v2.proposal-enabled` và `VITE_ORDER_V2_PROPOSAL_ENABLED`. Mặc định các cờ mới tắt. Khi ngừng thử, tắt cờ FE rồi BE, giữ lịch sử và tệp đã chốt.

## Kiểm tra trên dữ liệu tạm

1. Manager nhận đơn, bắt đầu khảo sát đã xác nhận, mở biên bản, thử dùng một ảnh cho nhiều phát hiện. Thử cập nhật cùng bản nháp từ hai phiên. Phiên cũ phải bị từ chối. Đợi trạng thái đã lưu trước khi rời màn hình.
2. Chốt, đối chiếu bản công bố bằng tài khoản khách sở hữu đơn. Kiểm tra tệp nội bộ và trường người tham dự không xuất hiện. In bản công bố qua trình duyệt nếu cần PDF. Hiệu chỉnh có lý do và không sửa phiên bản cũ.
3. Kiểm tra phát hiện chưa xử lý và kết luận chưa đạt ngăn chuyển sang READY_FOR_QUOTATION. Không tự tạo checklist từ phát hiện.
4. Tại SCOPE_PREPARATION, Manager mở phương án. Thử sửa mô tả, mục đích, nội dung công việc và so sánh. Vẽ lại vùng, xem tác động trước khi lưu. Vùng bỏ sót đối tượng phải bị chặn. Kiểm tra khôi phục tạo nháp khác và giữ nguyên head của Customer.
5. Chạy `deploy/odms/verify_phase5.py` trong workspace thử nghiệm đã biên dịch. Các tình huống SQL/Java dùng giao dịch rollback và kho tệp giả. Đây chưa phải kiểm thử trình duyệt hoặc S3 thật.

## Giới hạn

PostGIS tính diện tích theo m². Số dịch vụ, công việc và POI là tổng cần rà soát trên đối tượng thay đổi. Manager có thể phát hành thay đổi văn bản hợp lệ. Thay đổi hình học hoặc phân bổ dịch vụ còn cần rà soát, chưa được đưa vào bản phát hành. Xem [phạm vi triển khai và kiểm thử](phase5-review.md).
