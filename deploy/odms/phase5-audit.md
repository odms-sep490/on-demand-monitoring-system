# Phase 5 · Đối chiếu P5-00 đến P5-38

Phạm vi là hai checkout local nhánh `feat/customer-order-flow`. Bảng ghi điểm kiểm tra và giới hạn của bằng chứng. Một dòng có test thành công chưa chứng minh mọi biến thể của yêu cầu. Chưa mở tính năng trên demo, chưa triển khai, chưa đủ điều kiện phát hành.

## Kết quả bổ sung

- [Kiểm thử xuyên suốt tới READY_FOR_QUOTATION](phase5-handoff-lab.md) với hai vòng khảo sát cho mỗi đơn, tư vấn đầu ra, thương lượng và đối chiếu biên nhận.

[Biên bản kiểm thử FE nối BE, đo tải và rollback ARM64](phase5-live-lab.md) cập nhật P5-08 đến P5-10, P5-30, P5-31 và P5-34 đến P5-38. Các dòng dưới đây ghi phạm vi kiểm thử ban đầu. Bản dự phòng ARM64 trong lab đọc được đơn sau khi ghi. Chưa kiểm tra image GHCR của server.

## Đối chiếu theo công việc

| Mục | Thành phần và bằng chứng kiểm tra |
|---|---|
| P5-00 | verify_phase5.py giới hạn nguồn ở pg_dump và truy vấn chỉ đọc. So sánh nội dung 187 bảng trước và sau. |
| P5-01 | phase5_order_foundation.sql chạy hai lượt trên cả bản sao có dữ liệu và bản chỉ có schema. Kiểm tra 122 entity và chặn thiếu service legacy. |
| P5-02 | OrderWorkflowTest, WorkflowFeatures và giao dịch JDBC kiểm tra vai trò, stage và khóa khi kết thúc. |
| P5-03 | WorkflowApiTest, SecurityAuthorizationTest, lệnh lặp và phiên bản cũ. Kiểm tra cặp cờ bằng check_phase5_pair.py. |
| P5-04 | WorkflowHistory, sự kiện cùng giao dịch, quyền xem ghi chú và phát lại. Chưa thử nhà cung cấp email thật. |
| P5-05 | OrderFilesTest và attachments kiểm tra tải tiếp, giới hạn dung lượng, liên kết chéo đơn, niêm phong. Kho tệp giả lập. |
| P5-06 | OrderPreflight kiểm tra chủ nháp, phiên bản và mục tệp. Xem trước không tạo đơn. |
| P5-07 | OrderDraftPostgresTest.liveSubmission kiểm tra gửi, tranh chấp tiếp nhận và gửi lại. Nhánh gửi lại dùng view thử nghiệm, view thật được kiểm tra riêng bằng JDBC. |
| P5-08 | Hai Manager nhận đồng thời chỉ một người thắng. Kiểm tra bàn giao và quyền người cũ. |
| P5-09 | OrderIntake và màn hình kiểm tra sơ bộ theo nhóm. Đối chiếu ứng viên nghi trùng, giữ quyết định ở Manager. |
| P5-10 | Kiểm tra hạn chế, lưu điều kiện và yêu cầu khảo sát. Không cấp phép Mission. |
| P5-11 | Hạn gốc, phối hợp tái sử dụng và khảo sát mới, miễn, thu hồi. |
| P5-12 | Hai đơn cùng Manager cạnh tranh lịch. Kiểm tra lịch đối ứng, thời gian di chuyển và xác nhận. |
| P5-13 | Đổi, rút, vắng mặt, khảo sát một phần, lịch tiếp theo và hủy độc lập với Order. |
| P5-14 | Báo cáo, minh chứng, ghi đồng thời và ẩn nội dung riêng tư. |
| P5-15 | Công bố, sửa báo cáo đã chốt và kiểm tra lại điều kiện báo giá. |
| P5-16 | ManagerProposalDrafts lưu nháp riêng, so sánh tác động, phục hồi thành nháp mới. |
| P5-17 | ScopeRework xử lý nguồn khi tách, tránh nhân số ảnh, mở nháp một lần và lưu phiên bản khi rút. Chỉ nhận Polygon cho phần thay mới, không tự cắt MultiPolygon. |
| P5-18 | ProposalServices kiểm tra nguyên tử và giữ việc chung. Phải rà lại dịch vụ và checklist khi đổi cấu trúc. Tách lượt chỉnh văn bản. |
| P5-19 | Yêu cầu theo trường, khóa phạm vi sửa, kiểm tra xung đột, rút phiếu. |
| P5-20 | Bổ sung từng phần, gửi lại, Manager phản hồi yêu cầu tư vấn. Không công khai nháp chưa gửi. |
| P5-21 | ScopeOffers kiểm tra phiên bản, phụ thuộc, rút và lịch sử đề xuất. |
| P5-22 | Veto của mục cha, đồng ý từng phần, không kế thừa sai. E2E mở nháp ở hai kích thước. |
| P5-23 | Xác nhận đúng phiên bản, PDF tiếng Việt, Admin kiểm tra ký trực tiếp. Đề xuất cấu trúc phải qua gửi lại. |
| P5-24 | Điều phối dừng khảo sát, khóa Order kết thúc, cô lập Mission khác. Chưa đi trọn thao tác đặt lại qua trình duyệt. |
| P5-25 | Lịch làm việc, gia hạn, tạm dừng, tiếp tục, từ chối phiên bản cũ. |
| P5-26 | Hai worker một mốc, một lần chuyển cấp. OrderLifecycle kiểm tra đã đọc, thời gian chờ, phiên bản chính sách và chạy lại. Chỉ áp dụng tự đóng cho đề xuất đủ điều kiện. |
| P5-27 | QuoteReadiness kiểm tra thiếu hồ sơ, quyền, consent và biên nhận hết hiệu lực. |
| P5-28 | Xác nhận Manager, lặp lệnh trả biên nhận cũ, vô hiệu khi thay đổi. |
| P5-29 | QuoteWorkloadTest và kiểm tra khối lượng dùng chung một lần. Chưa nối bộ tính giá Phase 6. |
| P5-30 | Customer xem lịch sử, Esc giữ lựa chọn, mở nháp theo revision. Kiểm tra Chromium bằng API mô phỏng. |
| P5-31 | Manager lọc theo hạn và lưu vị trí theo người dùng. Admin xem trước, duyệt và ghi lý do chính sách. |
| P5-32 | Timeline, tiến độ, xác nhận đã đọc riêng từng người. Chưa thử chuyển phiên trực tuyến nhiều máy. |
| P5-33 | Xét lượt tải dở có kiểm tra chính sách, loại READY và hồ sơ đã khóa, kiểm tra lại trên kho giả lập. |
| P5-34 | Kiểm tra tranh chấp nhận đơn, đặt lịch và nhắc hạn. Đo JDBC cục bộ, chưa xác minh tải HTTP toàn hệ thống. |
| P5-35 | 13 Order SINGLE_SERVICE, 0 không tương thích trước ghi thử. Chặn quay về legacy sau ghi dữ liệu mới. |
| P5-36 | Maven, Vitest, Chromium và hai bản sao PostgreSQL. Chưa kiểm tra toàn bộ hành trình bằng FE nối BE thật. |
| P5-37 | Mô phỏng rollback trước COMMIT, kiểm tra tên cờ, mô phỏng phục hồi digest. Chưa chứng minh image ARM64 dự phòng đọc được dữ liệu mới. |
| P5-38 | Bàn giao local theo bảng này và [hướng dẫn vận hành](phase5-review.md). Chưa nghiệm thu phát hành. |

## Kết quả và cách kiểm tra lại

Mỗi phép đo bên dưới gồm 20 lần gọi sau khi làm nóng. Đo từ Java đến PostgreSQL local trên dữ liệu thử, không gồm HTTP, trình duyệt hay dịch vụ ngoài. Ca có biên nhận hợp lệ dùng danh mục trên bản sao có dữ liệu.

| Phép đo | p50 (ms) | p95 (ms) |
|---|---:|---:|
| Hàng đợi Manager trên bản sao dữ liệu | 4,48 | 5,83 |
| Hàng đợi Manager trên bản sao schema có fixture | 3,49 | 4,43 |
| Kiểm tra sẵn sàng báo giá trên bản sao dữ liệu | 13,15 | 19,03 |

ESLint toàn FE đạt. Kiểm tra khoảng trắng FE dùng `git -c core.whitespace=cr-at-eol diff --check` để nhận diện CRLF trên Windows. Hai container PostgreSQL tạm của Maven và các container bản sao đã được gỡ sau khi chạy.

- Maven verify 3.083 test đạt, 0 bỏ qua. Sau chỉnh sửa chạy lại 164 test liên quan trên PostgreSQL tạm, 0 bỏ qua. Hai lượt có test trùng nhau.
- Vitest 505 tệp, 3.668 test đạt. Lượt sau 24 tệp, 82 test đạt. Typecheck và build thành công. Còn cảnh báo chunk lớn và eval trong lottie-web. jsdom cảnh báo pseudo-element.
- Playwright 8 ca trên Chromium ở 390 và 1366 px. Dùng API giả lập trên cùng origin, giới hạn trong e2e/phase5. Chạy `npx playwright test e2e/phase5 --workers=1` từ FE với cổng thử nghiệm riêng.
- Từ BE chạy `python -B -m unittest deploy.odms.test_check_phase5_pair deploy.odms.test_verify_phase5` và `python -B deploy/odms/check_phase5_pair.py ../ondemand-monitoring-web`. Khi diễn tập ghép phiên bản, truyền `--enabled-names` với tệp chỉ chứa tên cờ đang bật, mỗi dòng một tên, dùng tên property BE. Chỉ thêm `--schema-ready` sau xác minh migration. Thêm `--has-writes` nếu đã ghi dữ liệu mới. Kiểm tra tĩnh không xác thực cấu hình runtime.
- Sau khi biên dịch và chạy OrderDraftPostgresTest trên PostgreSQL tạm bằng JDK 21, chạy `python deploy/odms/verify_phase5.py` trong cây kiểm thử riêng. Xem hai kết quả migration x2, rollback, xác nhận nguồn không đổi và kiểm tra container tạm đã dừng.
- Khi chuyển sang Phase 6 chỉ đọc qua QuoteReadiness.handoff sau kiểm tra lại quyền và hiệu lực. Chưa cho phép hạ schema hoặc dùng lại ứng dụng cũ sau ghi. Giữ cờ ghi tắt tới khi đã thử cặp image và khôi phục trên môi trường tách biệt.
