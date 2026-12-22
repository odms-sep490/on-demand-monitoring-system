# P4-11 · Tính lại và khôi phục checklist nháp

## Phạm vi

Áp dụng cho Customer sở hữu nháp V3 đang hoạt động khi bật các cờ của P4-06. V1/V2 giữ đường ghi cũ. Bản trước nâng cấp V2 không được dùng để hạ phiên bản V3. Không sửa Order đã gửi, báo giá, hợp đồng hoặc Mission.

Chạy `add_checklist_recovery.sql` sau `add_reference_annotations.sql`. ObjectCatalogSchema cũng chạy migration này khi khởi tạo module checklist. Cần cập nhật schema trước khi chạy BE mới. FE chỉ mở lịch sử khi BE trả `recoverySchema=1`.

## Hợp đồng API

Đường dẫn gốc là `/api/order-drafts/{id}/checklists/draft`.

- GET `/history` trả các điểm V3 còn hạn, mới nhất trước. Mỗi điểm chứa phiên bản trước thao tác, phiên bản kết quả, mã thao tác, mốc hết hạn theo mili giây Unix và thời gian hoàn tác nhanh còn lại.
- POST `/preview` dùng version hiện tại, operationId mới, choices rỗng và action. Không truyền thêm dữ liệu chỉnh sửa vào action. FE so sánh preview với bản đang mở. PUT vào đường dẫn gốc dùng cùng nội dung kèm confirmation. Khi bản máy chủ thay đổi cần xem lại. Không gộp tự động một thao tác khôi phục vào phiên bản khác.
- REFRESH với part ALL cập nhật mốc cấu hình sau khi kiểm tra lại. Giữ lựa chọn hiện có hoặc đặt defaults để tính lại toàn bộ lựa chọn theo mặc định. Liên kết không hợp lệ vẫn chặn thao tác.
- RESTORE nhận pointId và part ALL, CHOICES, POIS, REQUESTS hoặc PHOTOS. CHOICES còn lọc theo objectId, applicationId và code. ALL phục hồi cả phạm vi tạm. Các phần được dựng lại theo quy tắc đang dùng. Không chép đè toàn bộ JSON cũ.
- RESET với part CHOICES bỏ tùy chỉnh theo phạm vi. Giao diện cũng dùng luồng preview lựa chọn cho đặt lại và phân bổ bằng chứng khi tách/gộp.
- SCOPE với part ALL nhận filter.paused là danh sách ID dịch vụ áp dụng và filter.boundary là các cặp kinh độ, vĩ độ chưa đóng vòng. Tối đa 100 đỉnh trong vùng ban đầu. Bỏ boundary để quay lại vùng gốc. Đối tượng không nằm trọn trong vùng tạm dừng toàn bộ nguồn liên quan. Giữ ý định, vị trí, yêu cầu và ảnh, loại nguồn tạm ngừng khỏi tổng bằng chứng. Cần bật lại trước khi hoàn tất. Thao tác này chỉ điều chỉnh phạm vi tính checklist trong nháp, không sửa vùng bay hay xóa dịch vụ Phase 3.

## Lưu trữ và khôi phục

BE khóa nháp và kiểm tra lại phiên bản cấu hình trước khi ghi. Điểm khôi phục, liên kết ảnh, phiên bản và biên nhận nằm trong cùng giao dịch. Gửi lại cùng thao tác khi còn ở phiên bản kết quả trả bản đã lưu. Nếu có lần ghi khác xen giữa, tải lại phiên bản mới nhất. Khôi phục luôn tạo phiên bản mới.

Hoàn tác nhanh trong 15 giây. Giữ 10 điểm V3 đầy đủ, sau đó bỏ các trường có thể tính lại ở điểm cũ và giữ dữ liệu nguồn cùng tham chiếu ảnh đến hết 24 giờ. Hết hạn được kiểm tra trực tiếp khi đọc và áp dụng. DraftReferenceCleanup dọn theo lô và không giải phóng ảnh còn được ghim. Biên nhận checklist được lưu riêng với biên nhận V2.

## Kiểm tra

OrderDraftPostgresTest kiểm tra quyền, xác nhận, gửi lại, xung đột, rollback khi ghi thất bại, ảnh đã gỡ, đổi cấu hình, tạm ngừng dịch vụ, thu hẹp vùng, khôi phục từ bản gọn và hết hạn. HistoryPanel.test.tsx kiểm tra xác nhận, xử lý lỗi xem trước, nhận diện phần thay đổi và bảo toàn nhóm có cùng mã.
