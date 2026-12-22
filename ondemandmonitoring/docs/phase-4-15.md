# P4-15 · Điều kiện báo giá và bản chốt thử

## Chạy trên PostgreSQL thử nghiệm

1. Chuẩn bị bản sao theo P4-13 và P4-14. Chạy `add_checklist_readiness.sql` sau `add_checklist_review.sql` trong một giao dịch. Không chạy trên DB demo.
2. Giữ cấu hình review P4-14. Bật `ODMS_OBJECT_CHECKLISTS_SNAPSHOT_SANDBOX=true` trên bản sao có tên khớp `odms%copy%`. Mặc định chưa cho phép miễn khảo sát. Chỉ để mô phỏng chính sách miễn, thêm `ODMS_OBJECT_CHECKLISTS_TRIAL_WAIVER_ENABLED=true`. Không bật gửi đơn thật.
3. Tạo snapshot V3 thử. Manager mở màn hình duyệt đơn, xem danh sách điều kiện, xử lý các mục còn thiếu. Việc tư vấn và xác nhận hướng dẫn tách biệt với mô phỏng Customer đồng ý.
4. Chọn kết quả khảo sát giả lập, nhập kết luận hoặc lý do miễn, làm rõ dịch vụ và đánh dấu phản hồi cho từng mục nếu cần. Nhấn **Kiểm tra lại**. Khi 16 điều kiện đầu đạt, Manager có thể **Chốt thử checklist**.

## Giao tiếp giữa các phase

POST `/api/orders/{order}/scope-revisions/{scope}/checklist-review/readiness` chỉ dành cho Manager có quyền xem Order. Body gồm `version` của review, `simulation` tùy chọn và `confirm` khi chốt. Lần đọc ban đầu chỉ truyền version. Thiếu kết quả khảo sát được xem là chưa xác minh. Dữ liệu giả lập chỉ lưu khi chốt.

BE trả trạng thái, mã nguyên nhân, nguồn và đường dẫn xử lý cho từng điều kiện. Yêu cầu bổ sung được nhóm theo trường. Thay đổi ngoài trường đã mở hoặc ảnh hưởng nhiều nguồn đang khóa chặn chốt. Manager cần xem xét mở rộng phạm vi ở Phase 5. Không tự động sửa snapshot Customer.

Token xác nhận gắn người thao tác, nội dung mô phỏng và đầu ra đã tính. BE kiểm tra lại dưới khóa đơn và cấu hình. Một cặp scope và phiên bản duyệt chỉ có một bản chốt. Thao tác duyệt tiếp tạo phiên bản khác. Bản chốt trước giữ nguyên.

`payload` phiên bản 1 dùng bộ khóa Order, scope, revision checklist và version duyệt. Mỗi phần tử work là một công việc. Dùng members để lần về nguồn, inputs để xem yêu cầu bằng chứng, POI và tiêu chí. Không cộng tiền theo số nguồn của việc gộp. Khi tách, các đầu ra vẫn tham chiếu yêu cầu gốc để Phase 5 phân bổ, không tự nhân số lượng ảnh hoặc tính giá. Không chuyển ghi chú nội bộ sang payload.

Đây là dữ liệu thử có `sandbox=true`. Phase 5 phải lấy khảo sát và phản hồi từ nguồn xác thực, kiểm tra lại quyền chỉnh sửa trước khi ghi. Phase 6 kiểm tra lại các điều kiện trước khi phát hành. Không dùng bản chốt thử làm căn cứ tạo báo giá, hợp đồng, Mission hay giao dịch.
