# Phase 5 · Xem xét Order trước báo giá

Phạm vi triển khai thử nghiệm từ P5-17. Chưa phê duyệt mở luồng trên server. Đọc cùng [nền tảng Order](phase5-order-foundation.md), [tệp](phase5-order-files.md), [lịch sử](phase5-order-history.md) và [khảo sát](phase5-survey-reports.md).

## Điều kiện chạy

Áp dụng manifest `phase5_order_foundation.sql` bằng psql trên bản sao đã kiểm tra, kể cả khi chỉ bật chức năng lập phương án. Không chạy riêng từng migration hoặc đưa các bảng thử nghiệm Phase 4 vào schema ứng dụng. Giữ sandbox tắt. Giữ cấu hình đọc đối tượng, dịch vụ, checklist và review của P2–4. Không tự bật biến trong môi trường đang chạy.

Cột BE dưới đây ghi phần giữa `odms.order-v2.` và `-enabled`. FE sử dụng `VITE_ORDER_V2_<TÊN>_ENABLED=true` khi build. Các cờ con phụ thuộc cờ nền `odms.order-v2.enabled` và quyền của vai trò hiện tại. Tắt cờ FE không thay thế kiểm tra quyền ở BE.

| Task | BE | FE | Điểm vào và điều kiện |
|---|---|---|---|
| 17–18 | review, assignment, proposal | PROPOSAL | Manager phụ trách mở phương án tại SCOPE_PREPARATION. `/api/order-intake/{id}/plan` |
| 19–20 | review, supplement, field-request, files | FIELD_REQUEST, FILES | `/api/order-supplements/{id}`. Chỉ người nhận được trả lời. Tệp theo vòng và mục. |
| 21–23 | review, proposal, confirmation, offer | OFFER | `/api/order-offers/{id}`. POST phát hành, /reply lưu hoặc gửi, /close rút hoặc xác nhận. |
| 23 | review, proposal, confirmation, offer, files, offline-confirmation | OFFER, OFFLINE_CONFIRMATION | Manager tải phiếu ký. Admin độc lập kiểm tra PDF ở `/api/order-offline/{id}`. Mặc định tắt. |
| 24 | review, closure | CLOSURE | `/api/order-closure/{id}`. Điều phối dừng chuyến khảo sát đã khởi hành trước khi hủy. |
| 25–26 | deadline, deadline-job, notification | DEADLINE | `/api/order-deadlines`. Job mặc định cách 300000 ms khi bật. Chỉ tạo nhắc nội bộ. |
| 27–29 | review, survey, appointment, report, confirmation, readiness, live-readiness | LIVE_READINESS | `/api/order-readiness/{id}`. GET xem trước, POST chốt sau khi Manager đánh dấu xác nhận. |
| 30–33 | progress, notification | PROGRESS | `/api/order-progress/{id}`. POST /read chỉ ghi nhận thông báo đã giao cho chính người gọi. Admin xem số tệp tải dở hết hạn tại `/api/order-progress/files/expiry-preview`. |

## Kịch bản kiểm tra

| Task | Thao tác | Kỳ vọng và bằng chứng |
|---|---|---|
| 17–18 | Tách vùng, chọn nguồn trùng, bỏ dịch vụ có công việc chung, thử khôi phục | Kiểm tra nguồn, diện tích, không tự nhân số bằng chứng. Xem CheckOrderWorkflow.surveyReports, ProposalObjects và ProposalServices. |
| 19–20 | Gửi một phần, rút mục, sửa cùng trường từ hai phía | Phát hiện xung đột, giữ phản hồi theo phiên bản. Xem CheckOrderWorkflow.supplements và SupplementMerge. |
| 21–23 | Đề nghị giữ nguyên phạm vi, rút bản đầu, phản đối bản hai, đồng ý từng nhóm và xác nhận bản ba hai lần | Một xác nhận theo offer. Tải PDF theo đúng offer đã xác nhận ở /{offer}/confirmation.pdf. Tài liệu gồm mã phạm vi và các thay đổi, không chứa ghi chú nội bộ. Xem CheckOrderWorkflow.offers và ScopeOffers. |
| 24 | Hủy khi đã xuất phát, điều phối dừng, xác nhận hủy | Đóng đúng Order. Đối chiếu Mission khác vẫn SCHEDULED. Xem CheckOrderWorkflow.visitChanges. |
| 25–26 | Gia hạn, giữ, tiếp tục, chạy job lặp lại | Không nhân bản thông báo cùng mốc. Kiểm tra khóa theo phiên bản và nghĩa vụ. |
| 27–29 | Thử Customer, Manager khác, hồ sơ thiếu, token cũ. Chốt đơn đủ điều kiện, gửi lại và mở lại | CheckOrderWorkflow.verifyReceipt kiểm tra hai nguồn dùng chung hai ảnh, cùng mã thao tác trả về cùng biên nhận. Mở lại yêu cầu xác nhận mới. Không sinh giá. |
| 30–34 | Mở tiến độ, đổi người dùng, đọc thông báo hai lần, kiểm tra tệp hết hạn | Không được đọc chéo. Đã đọc không thay đổi task. Preview chỉ đếm tệp chưa hoàn tất, không có bucket/key, vòng chưa khóa và hết lease. Không xóa tệp READY hoặc chứng cứ đã nộp. |
| 35–36 | Chạy verify_phase5.py sau khi biên dịch và tạo báo cáo OrderDraftPostgresTest ở thư mục thử riêng | Script đọc nguồn bằng pg_dump và truy vấn read-only. Cố ý lỗi trước COMMIT, đối chiếu dữ liệu, chạy manifest hai lần, kiểm tra Hibernate, chặn trial và rollback fixture trên bản sao dữ liệu và bản chỉ có schema. |
| 37–38 | Chạy python -B -m unittest deploy.odms.test_verify_phase5 và python3 -B deploy/odms/test_update.py trên Linux | Kiểm tra chặn kết nối từ xa và mô phỏng rollback digest ngoại tuyến. Chưa kiểm tra cặp image ARM64 thật. |

## Phản hồi qua nhiều vòng

- Áp dụng cả manifest trước khi chạy BE mới. Migration `add_order_offer_reuse.sql` bổ sung câu trả lời công khai, khóa ngoại về phản hồi gốc và view xét điều kiện kế thừa. Không sửa phản hồi cũ. Cần cập nhật FE cùng BE để gửi lại phương án có ý kiến.
- Trước khi phát hành, Manager tải phương án gần nhất. Nếu trạng thái là `CHANGES`, gửi `respondingTo` bằng ID phương án đó và `answers` gồm đúng một cặp `field`, `text` cho từng phản hồi khác `ACCEPT`. BE lấy nhãn, nội dung khách đã gửi từ dữ liệu lưu, từ chối thiếu, trùng hoặc sai vòng. Giải thích được đưa vào mã đối chiếu và PDF.
- Chỉ Customer sở hữu đơn thấy danh sách `reusable`. Không chọn sẵn. Chỉ dùng lại đồng ý đã gửi ở vòng liền trước khi cùng scope, checklist, phiên bản đánh giá và cùng nội dung của mục cùng các mục cha. Một sự kiện xử lý xen giữa hai vòng, ngoài yêu cầu sửa, cũng chặn kế thừa. Mục đã có nháp mới phải được trả lời trực tiếp. Đổi ghi chú tạo phản hồi mới. Khi gửi, BE kiểm tra lại và gắn đúng phiên bản nguồn. Sau khi đồng ý mọi mục vẫn cần xác nhận riêng.
- Khi phát hành, BE lấy quan hệ cha con từ `order_monitoring_object_versions`, dịch vụ từ `order_object_services` và nguồn checklist từ `order_checklist_item_sources`. Cột `order_scope_offers.dependencies` lưu khóa các mục cha được đề xuất và mã đối chiếu cho từng mục, bao gồm cả nội dung và lý do. Phương án cũ thiếu dữ liệu này vẫn dùng phép so sánh toàn bộ danh sách, không cập nhật ngược.
- Địa chỉ ảnh hưởng mọi đối tượng. Tên và mô tả của đối tượng cha ảnh hưởng đối tượng con. Mục đích dịch vụ ảnh hưởng các việc có nguồn từ dịch vụ đó. Việc dùng chung phải khớp tất cả nguồn. Với việc chưa gắn nguồn, kiểm tra mọi dịch vụ của đối tượng. Thay đổi ở nhánh khác hoặc sắp xếp lại danh sách không tự làm mất đồng ý. Phản đối mục cha ở vòng trước hoặc trong phản hồi hiện tại chặn dùng lại đồng ý của mục con.
- Lịch sử hiển thị thay đổi, mục thêm và mục bỏ so với bản hiện tại. `lastRespondedId` chỉ trỏ tới phiên bản trước đã có phản hồi gửi đi. `lastConfirmedId` trỏ tới bản từng xác nhận. Đây là mốc để so sánh, không khôi phục hiệu lực báo giá.
- `GET /api/order-offers/{id}/{offer}/proposal.pdf` tải bản đề xuất tham khảo theo phiên bản, kể cả bản đã rút. `confirmation.pdf` yêu cầu xác nhận đã lưu. Cả hai chỉ dành cho Customer của đơn và Manager phụ trách. Khi báo giá luôn kiểm tra lại hiệu lực qua readiness.

## P5-25 và P5-26 · Lịch và cảnh báo

- Chạy toàn bộ manifest trước khi khởi động BE mới. Migration nền `add_order_workflows.sql` bổ sung cột nullable `stage_clock_version`, kể cả khi tắt chức năng lịch. Phần lịch dùng `add_order_work_calendar.sql`, `add_order_stage_clocks.sql` và `add_order_review_alerts.sql`. Chỉ mở màn hình khi có các cờ Order, review và deadline hiện hành. Lịch mặc định tắt. Không tạo sẵn bản ghi cấu hình, không chuyển hạn đã có sang giờ làm việc.
- Admin vào **Lịch làm việc → Hạn tự động theo giai đoạn**. Mỗi giá trị trong `stageMinutes` là số nguyên từ 1 đến 14.400 phút làm việc. Bỏ trống để không cấp tự động. Áp dụng cho tiếp nhận đơn, kiểm tra sơ bộ, đánh giá khả thi, khảo sát hiện trường, chuẩn bị phương án và kiểm tra trước báo giá. Không cấp cho thời gian chờ Customer, đã sẵn sàng báo giá hoặc đã kết thúc. Hạn được truyền trực tiếp luôn được ưu tiên.
- Ghi hạn và phiên bản lịch vào `order_stage_clocks` trong cùng giao dịch với thao tác chuyển giai đoạn. Nếu đơn chỉ tăng phiên bản trong giai đoạn đã cấp hạn tự động thì giữ hạn, lần gia hạn và trạng thái tạm dừng. Khi chuyển giai đoạn, chỉ dùng cấu hình tại thời điểm mới. Không thay đổi thời hạn giấy tờ, biên bản hoặc lịch hẹn.
- Khi đã bật deadline-job và notification, job xét tối đa 50 nghĩa vụ nội bộ tự cấp hạn quá hạn mỗi lượt. Khóa hàng workflow bằng SKIP LOCKED. Bảng `order_stage_escalations` lưu một lần cho mỗi lần bắt đầu giai đoạn và phiên bản hạn. Admin xem **Cảnh báo xử lý → Quá hạn cần Admin xử lý**. Không đặt cảnh báo khi đang tạm dừng hoặc chờ duyệt gia hạn. Giai đoạn đã chuyển hoặc hạn đã được gia hạn không còn hiển thị cảnh báo cũ. Không tự hủy Order hay gửi email.
- Ở phần tiếp nhận đơn, Admin mở **Lịch làm việc**. GET và POST `/api/order-deadlines/settings/calendar` dùng phiên bản hiện tại. Mỗi lần lưu tạo một phiên bản bất biến. Một ca chung cho các thứ được chọn, tối thiểu 60 phút, theo Asia/Ho_Chi_Minh. Danh sách ngày nghỉ gồm tối đa 366 ngày cụ thể. Hai Admin sửa cùng phiên bản thì chỉ một bản được ghi.
- Manager phụ trách hoặc Admin chọn **Thời hạn → Cách gia hạn → Theo lịch làm việc**. Gửi `EXTEND` với `minutes` từ 1 đến 14.400 và `calendarRevision`, không kèm ngày. Cộng từ hạn hiện tại nếu còn hiệu lực, nếu không thì từ thời điểm xử lý. Khi hết ca, tính tiếp ở ca kế tiếp. Một giờ từ 16:30 thứ sáu với ca 08:00–17:00 và nghỉ thứ bảy, chủ nhật, thứ hai sẽ đến hạn 08:30 thứ ba.
- Mỗi nghĩa vụ đã áp dụng lịch giữ bản lịch đó khi tạm dừng, tiếp tục và gia hạn theo phút, kể cả sau khi Admin thay đổi cấu hình. Chọn hạn cụ thể sẽ chuyển nghĩa vụ về tính giờ liên tục. Thời điểm rà soát tạm dừng, hạn khảo sát và lịch hẹn vẫn là thời điểm tuyệt đối. Yêu cầu gia hạn chuyển trách nhiệm xử lý cho Manager nhưng không tự thay đổi hạn của khách.
- **Cảnh báo xử lý** lọc bằng `milestone` trước khi phân trang, `page` bắt đầu từ 0, tối đa 100 dòng mỗi trang. Ngoài nhắc hạn, Admin có thể kiểm tra quyền người phụ trách, sai lệch với sự kiện gần nhất và thiếu yêu cầu đã phát hành. Đây là chẩn đoán trực tiếp từ view, không ghi thêm thông báo cho khách hay tự đổi trạng thái.
- CheckOrderWorkflow kiểm tra quyền, thời hạn thực tế trên đề xuất, đổi lịch khi tạm dừng và lỗi giả lập bằng savepoint. WorkCalendarTest kiểm tra cuối ca, ngày nghỉ, tính ngược thời gian và tuần tự hóa. Playwright dùng API giả lập, phần tính hạn thực được kiểm tra riêng qua Java và PostgreSQL.

## Bàn giao và giới hạn

Xem [đối chiếu P5-00 đến P5-38](phase5-audit.md) để biết các lần chạy mới nhất và điều kiện mở tính năng.

- Bản ghi chốt gồm order, scope, phiên bản workflow và order sau chốt, người duyệt, vân tay và payload JSON. Chỉ gọi QuoteReadiness.handoff trong ngữ cảnh Manager có quyền. Phải kiểm tra lại trước khi dùng. Payload nội bộ có dữ liệu hồ sơ, không đưa nguyên văn lên FE hoặc log. Không kết nối bộ tính giá legacy.
- Khi bật thêm `rework` và `VITE_ORDER_V2_REWORK_ENABLED` cùng luồng gửi, tệp và đề xuất, POST `/api/order-offers/{id}/rework` mở nháp để khách kiểm tra thay đổi hình học hoặc dịch vụ và gửi lại. Phản hồi này chưa xác nhận phạm vi cuối. Tách thay đổi văn bản thành lượt riêng. Rút đề xuất lưu lại nháp chưa gửi và trả về nội dung trước đó. Manager trả lời yêu cầu tư vấn trong từng vòng bổ sung. Chưa xác minh OSM thật và sao chép đơn đã đóng qua trình duyệt.

### P5-23 · Kiểm tra bản ký trực tiếp

1. Chạy manifest trên bản sao trước khi bật. Bật thêm `odms.order-v2.offline-confirmation-enabled=true` và `VITE_ORDER_V2_OFFLINE_CONFIRMATION_ENABLED=true` cùng các cờ ở bảng trên.
2. Manager phụ trách mở đề xuất còn hạn và tải phiếu ký. Đối chiếu mã phiên bản với khách hàng. Khi đã ký, mở lượt tải, gửi một PDF tối đa 20 MB, nhập thời điểm ký và xác nhận chứng kiến.
3. Admin mở đơn chờ phản hồi đề xuất, tải PDF và tự đối chiếu chữ ký, nội dung, mã phiên bản. Ghi lý do cho cả hai quyết định. Từ chối giữ nguyên đề xuất và cho phép gửi lượt mới. Chấp thuận ghi nhận người duyệt thực tế trong lịch sử và chuyển sang kiểm tra trước báo giá. Đây là kiểm tra thủ công.
4. Mỗi lượt gắn với người phụ trách, khách hàng, đề xuất và phiên bản phản hồi. Sau khi có phản hồi mới, rút đề xuất, hết hạn hoặc thay đổi phiên bản đánh giá, lượt cũ không thể được duyệt. Không dùng lại bản ký để tự xác nhận đề xuất mới.
5. Tắt cờ để dừng nhận và duyệt bản ký. Xác nhận đã chốt vẫn đọc được bằng API PDF hiện có. Kiểm thử `CheckOrderWorkflow.signedTest` dùng kho tệp trong bộ nhớ, không gọi S3.
- Biên nhận hỗ trợ nhóm bằng chứng chuẩn đã hợp nhất. Thời lượng của mỗi video trong nhóm bằng tổng giây chia số clip. Các yêu cầu riêng chưa quy đổi hoặc kế hoạch chỉnh checklist bị chặn. QuoteWorkloadTest kiểm tra 4 đối tượng, 5 dịch vụ, 13 việc, 38 ảnh bị chặn cho tới khi tăng thành 39 ảnh, hai video 30 và 60 giây. Đây là test tính khối lượng độc lập, chưa đi trọn từ gửi đơn tới tái xác nhận trên DB.
- Admin xem trước và duyệt chính sách tại `/api/order-progress/lifecycle` với cờ `lifecycle`, `progress` và UI tương ứng. Khi bật thêm `files` và `retention`, lúc 03:25 giờ Việt Nam xử lý tối đa 25 lượt tải dở đủ điều kiện. Với `auto-closure`, job nhắc hạn và quyền rút đề xuất, lúc 03:40 xét tối đa 20 đề xuất quá hạn chưa trả lời. Tính thời gian chờ từ mốc muộn nhất giữa hạn, lần đọc nhắc hạn và hiệu lực chính sách. Chưa duyệt chính sách thì không xử lý.
- Kiểm thử FE bằng Playwright với API giả lập ở e2e/phase5/review.e2e.ts. Ba browser context tách riêng ở 390 và 1366 px. Kiểm tra xem bản cũ, Esc giữ lựa chọn, xác nhận, chốt và xem trước số lượt tải dở. Chưa nối các context với BE, Cognito hoặc S3 thật.
- Khi chốt xong, Manager phụ trách có thể mở lại với lý do qua POST /api/order-readiness/{id}/reopen. Biên nhận cũ vẫn tồn tại để truy vết, đọc qua handoff sẽ bị chặn. Cần xác nhận lại trước khi chốt. Không mở luồng tính giá Phase 6 đến khi nghiệm thu đủ các nhánh trên.

## Phát hành và phục hồi

1. Trong CI dùng schema tạm và fixture tổng hợp. Giữ bước đọc bản sao demo trên máy phát triển. Không cấp CI quyền đọc DB demo. Kiểm tra tên cờ, schema, API, lint, typecheck, test, build trước khi mở thử.
2. Kiểm thử BE mới với FE cũ khi cờ tắt, sau đó FE mới với BE mới trên DB tạm. Tắt cờ FE tương ứng khi BE chưa hỗ trợ. Xác minh Order legacy, quyền đọc lịch sử và tải tệp trước khi mở ghi.
3. Khi có lỗi, ngừng nhận ghi mới và job, giữ bản đọc được các revision đã phát sinh. Chỉ phục hồi image theo digest nếu bản trước tương thích schema và dữ liệu mới. Nếu không, sửa tiến bằng bản tương thích. Không drop bảng, không dùng ddl-auto=create và không ghi đè DB bằng bản sao cũ. Index concurrent chạy sau COMMIT cần kiểm tra riêng.
4. Chưa có thay đổi workflow GitHub, server, AWS hoặc cấu hình demo trong đợt này.

### Điều kiện loại bản BE cũ

Tại commit BE `f37295c4`, lớp Order khai báo quan hệ service_id bắt buộc. Sau khi nâng schema, chạy `psql -X -v ON_ERROR_STOP=1 -f deploy/odms/check_phase5_legacy.sql` trong kết nối chỉ đọc tới DB cần kiểm tra. Script chỉ in số lượng. Nếu phát hiện Order theo đối tượng, workflow hoặc biên nhận mới, dừng quy trình phục hồi BE chỉ hỗ trợ một dịch vụ. Không sửa dữ liệu để vượt qua bước này. Nếu script thành công vẫn cần kiểm tra image dự phòng thực tế, đặc biệt khi có ghi đồng thời.

| FE | BE | Cách vận hành |
|---|---|---|
| Cũ | Mới | Giữ submit tắt khi chưa kiểm tra UI cũ đọc được Order mới. |
| Mới | Cũ | Tắt cờ UI mới trước build. Chỉ xem xét nếu chưa có dữ liệu phụ thuộc Phase 5. |
| Mới | Mới | Bật đọc trước, thử bằng dữ liệu tổng hợp, mở từng nhóm ghi sau khi thông qua kiểm thử. |
| Dự phòng | Dự phòng | So khớp digest, chạy kiểm tra loại trừ và đọc lại cả hai mô hình trước khi chuyển lưu lượng. |

Kiểm thử trên máy phát triển gồm 11 bài mô phỏng cập nhật và khôi phục image, 4 bài kiểm tra bảo vệ DB, 2 hành trình Chromium với API giả lập và kiểm tra Hibernate trên 122 entity. Không có bằng chứng image dự phòng thực tế đọc được mọi phiên bản mới.

## Kiểm tra bổ sung P5-21 đến P5-23

- Maven chạy 156 test liên quan trên PostgreSQL tạm sau khi thêm phản hồi và kế thừa. Endpoint tải bản đề xuất được bổ sung sau lượt Maven, biên dịch bằng javac và kiểm tra qua CheckOrderWorkflow. Kiểm tra PDF bằng PDFBox gồm phiên bản đã rút, mã đối chiếu, nội dung công khai và phân biệt với bản xác nhận.
- Playwright kiểm tra hai kích thước màn hình với API giả lập. Tải bản đề xuất cũ rồi nhấn Esc phải trở về bản đang xử lý, giữ nguyên lựa chọn chưa gửi và vẫn yêu cầu xác nhận riêng.

## Kết quả kiểm tra local trước đợt bổ sung

| Hạng mục | Kết quả |
|---|---|
| BE | Maven verify 3.072 test đạt, không bỏ qua. Sau đó chạy lại 58 test liên quan có QuoteWorkloadTest. Bản bổ sung gửi nguyên phạm vi được biên dịch riêng và chạy trong bộ JDBC. Chưa chạy lại toàn bộ Maven sau các chỉnh sửa này. |
| FE | Vitest với 4 tiến trình tách biệt, 503 tệp và 3.656 test đạt. ESLint, typecheck và Vite build đạt. Có cảnh báo chunk lớn hơn 500 kB. |
| Giao diện | Playwright 2/2 trên Chromium, gồm thao tác Esc khi xem lịch sử và giữ lựa chọn chưa gửi. |
| Dữ liệu | 187 bảng nguồn được đối chiếu trước và sau. 13 Order cũ đều thuộc SINGLE_SERVICE. Giao dịch fixture rollback, cả hai DB tạm qua bước kiểm tra rollback trước COMMIT và chặn bản cũ sau ghi thử. |
| Triển khai | Chưa bật cờ môi trường, chưa push, chưa triển khai. |
