# P4-13 · Snapshot và truy vết checklist

## Ranh giới

Chức năng gửi thử chỉ có trên PostgreSQL dùng một lần với tên khớp `odms%copy%`. Cần bật wizard, đọc và lưu dịch vụ, checklist V3, cùng `ODMS_OBJECT_CHECKLISTS_SNAPSHOT_SANDBOX=true`. Giữ `ODMS_OBJECT_SERVICES_SUBMIT_ENABLED=false`. Không bật scheduler, các kết nối AWS, thanh toán, AI hoặc thiết bị thật trên bản sao. Dùng kho ảnh giả trong kiểm thử.

## Cài đặt trên bản sao

1. Dùng schema hiện tại với các migration phạm vi, dịch vụ, POI, ảnh và nháp V3 đến P4-12. Giữ nguyên ID cũ và khóa (id, order_id).
2. Trước khi chạy Hibernate validate với mapping mới, chạy `add_checklist_snapshots.sql` rồi `project_checklist_snapshot.sql` trong giao dịch. Các file nằm tại src/main/resources/seeddata/migrations. Cột item_key cần tồn tại trước khi khởi động BE mới với chế độ validate. Script bootstrap cho DB mới cũng tạo cột và chỉ mục tương ứng. Không chạy riêng bootstrap để thay thế migration M4.
3. Riêng trên bản sao, đặt `SET odms.isolated_test='on'` trong phiên chạy `sandbox_order_object_services.sql` của P3. Migration này cho phép service_id rỗng với OBJECT_SERVICES và kiểm tra head khi commit. Không đăng ký tự chạy.
4. Chạy `verify_current_schema.sql`, sau đó `src/test/resources/sql/test_checklist_snapshot.sql` với cùng cờ phiên. Fixture kiểm tra khóa, POI, yêu cầu riêng và tham chiếu ảnh, buộc kiểm tra ràng buộc hoãn rồi rollback.
5. Kết thúc kiểm thử bằng cách hủy DB dùng một lần. Để ngừng ghi thử chỉ cần tắt cờ sandbox. Không hạ schema hoặc xóa dữ liệu đã gửi để quay lại đọc legacy.

## Hợp đồng

Customer gọi POST `/api/order-drafts/{id}/checklists/sandbox-snapshots` với version và operationId dạng UUID cho nháp CHECKLISTS_READY. Gửi lại cùng khóa và version trả cùng orderId, revision và scopeId. Một version đã chốt không thể tạo thêm bản bằng khóa khác. Nháp vẫn có thể sửa để mô phỏng lần chốt tiếp theo. Đơn thử dùng giờ giả định 07:00–11:00 và thời hạn 30 ngày, không tạo báo giá hoặc Mission.

BE kiểm tra lại người sở hữu, phiên bản, cấu hình và kết quả tính trước khi chốt. Mỗi lần chốt tạo một scope V2 tương thích với bộ đọc dịch vụ, cùng một bộ checklist V3 bất biến có FK tường minh tới scope. Cập nhật head sau khi ghi đủ các quan hệ. Nguồn không chọn vẫn giữ policy, ý định và lựa chọn gốc nhưng không tạo việc giả. Yêu cầu riêng giữ nguyên nội dung và từng đích để P4-14 chuẩn hóa. Ảnh lưu bằng ID, không chép dữ liệu nhị phân.

Customer sở hữu đơn và Manager xem lịch sử từ chi tiết đơn. GET `/api/orders/{order}/checklist-history` liệt kê các revision. Thêm `/{revision}` để đọc dữ liệu công khai của một bản. Giao diện so sánh theo item_key. Legacy dùng mã mẫu hoặc ID dòng hiện có, hiển thị “Phạm vi theo đơn” và không tạo đối tượng thay thế. Truy vết tự động dựa trên cùng đối tượng, mã checklist và lượt dịch vụ. Quan hệ thay thế khác mã hoặc khác lượt dịch vụ cần quyết định nghiệp vụ riêng, không suy đoán theo tên.

## Kiểm thử tự động

OrderDraftPostgresTest.snapshotReplayAndHistory chạy khi ODMS_TEST_JDBC_URL trỏ tới bản sao đúng tên. ChecklistPostgresTest dùng DB odms_checklist_verification và schema ngẫu nhiên. FE có ChecklistHistory.test.tsx cho đọc theo nhu cầu, so sánh và bảo toàn công việc trùng tên.
