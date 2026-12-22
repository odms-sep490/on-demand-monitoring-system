# P2-00 đến P2-07 · Danh mục đối tượng giám sát

[Xem kết quả kiểm thử, giới hạn và hướng dẫn rollback P2-07](phase-2-07-verification.md).

## Phạm vi

Cấu hình loại đối tượng, thư viện trường, ánh xạ quy tắc OSM, ngoại lệ quan hệ và hạn mức. Khi bật cờ tương ứng, Customer có thể tìm gợi ý OSM và Admin có thể chuẩn bị dữ liệu bản đồ. Ảnh tham khảo dùng kho tệp riêng theo prefix môi trường. Chỉ tạo Order khi Customer xác nhận gửi.

| Cờ | Mặc định | Tác dụng |
|---|---|---|
| ODMS_OBJECTS_ADMIN_ENABLED | false | BE đăng ký API Admin và khởi tạo danh mục |
| VITE_ODMS_OBJECTS_ADMIN_ENABLED | false | FE hiển thị Đối tượng giám sát trong Cấu hình vận hành |
| ODMS_OBJECTS_WIZARD_ENABLED | false | BE mở API đọc danh mục, quản lý nháp và gửi đơn một đối tượng |
| ODMS_OBJECTS_SCOPE_READ_ENABLED | false | Duy trì lịch sử, đồng bộ khi bổ sung và chuyển ảnh đã gửi nếu tắt wizard |
| VITE_ODMS_OBJECTS_WIZARD_ENABLED | false | Mở quy trình nháp theo đối tượng. Giữ lối vào quy trình cũ |

Để kiểm tra phần Admin, dùng hai cờ Admin trên môi trường thử, khởi động lại BE và chạy lại Vite hoặc build lại FE. Tắt cờ giao diện trước khi tắt API tương ứng. Dữ liệu danh mục được giữ nguyên khi tắt. Không đưa mật khẩu vào các biến VITE.

## Migration và baseline

Khi một trong hai cờ BE được bật, ObjectCatalogSchema chạy add_monitoring_object_catalog.sql, add_order_drafts.sql, add_draft_object_origins.sql, add_osm_geometry_cache.sql, add_draft_references.sql và add_order_scopes.sql trong transaction trên PostgreSQL và lấy advisory lock trong transaction. Dùng chung script cho khởi tạo mới và nâng cấp. Nếu cần chạy SQL trước bằng psql, chọn đúng DB và schema thử nghiệm, dùng -X -1 -v ON_ERROR_STOP=1. Không dùng bootstrap_after_hibernate.sql trên DB có dữ liệu.

Sau lần khởi tạo đầu tiên, kiểm tra các giá trị sau trên DB thử.

| Bảng | Kỳ vọng |
|---|---:|
| monitoring_object_types | 13 |
| monitoring_object_field_definitions | 42 |
| monitoring_object_type_fields | 58 |
| monitoring_object_osm_rules | 11 |
| monitoring_object_relation_rules | 0 |
| monitoring_object_settings | 1 dòng, version 1 |
| monitoring_object_config_history | 0 |
| order_draft_references | 0 |
| order_reference_revision_links | 0 |

Phiên bản 0 chỉ tồn tại trong lúc seed ban đầu. Không đặt lại version để khôi phục dữ liệu. Chạy lại script sau khi chỉnh sửa hoặc xóa phải giữ cấu hình của Admin. Mọi thay đổi cấu hình thành công qua API ghi actor, thời điểm, thao tác và snapshot sau thay đổi. Danh mục có phiên bản chung để tránh các chỉnh sửa liên quan ghi đè lẫn nhau.

## Hợp đồng API

FE dùng apiRequest với lớp bọc ApiResponse của dự án. Kiểu cụ thể ở ObjectCatalog.java và OperatingConfig/objects/catalog.ts. Căn đường dẫn Admin là `/api/admin/monitoring-objects`. Mọi ghi cần `?version=N` lấy từ kết quả GET hoặc lần lưu gần nhất. Trả về toàn bộ danh mục ở phiên bản mới. HTTP 409 CONCURRENT_UPDATE yêu cầu người dùng tải lại. Không retry ghi tự động.

| Method | Đường dẫn thêm | Dữ liệu |
|---|---|---|
| GET | Trống | version, types, fields, mappings, relations, settings |
| POST | /types hoặc /fields | Tạo mới, mã duy nhất trong từng nhóm |
| PUT | /types/{code} hoặc /fields/{code} | Thay cấu hình của một loại hoặc trường, code bất biến |
| DELETE | /types/{code} hoặc /fields/{code} | Bảo vệ hai loại hệ thống, không xóa trường còn gán hoặc loại đang có quy tắc |
| PUT | /rules | Thay cả mappings và relations trong một giao dịch. FE gửi kèm phần còn lại không sửa |
| PUT | /settings | Toàn bộ ngưỡng và giới hạn. Các phần trăm dùng thang 0–100 |

GET `/api/monitoring-objects/catalog` chỉ cho Customer, trả version, types, fields và settings đã lọc. Không trả các ánh xạ, ngoại lệ nội bộ hoặc lịch sử. Hạn chế truy cập ở BE độc lập với việc ẩn tab.

- Mã gồm 2–48 ký tự in hoa, số hoặc dấu gạch dưới, bắt đầu bằng chữ. Đổi kiểu hoặc đơn vị cần tạo trường mới.
- Thứ tự mảng fields của mỗi loại là thứ tự hiển thị. required yêu cầu trả lời, có thể chọn Không rõ. Giá trị chưa trả lời khác với không rõ, số 0 và false.
- Chỉ cho chọn mã nhận diện trong ObjectCatalog.Rule. Số ưu tiên nhỏ trước. Các cặp ngoại lệ có hướng. WHOLE_AREA không tham gia ngoại lệ. P2-03 kiểm tra các điều kiện cứng trước khi áp dụng ngoại lệ.
- Bảo vệ loại và mã trường trả lời được tham chiếu trong nháp còn hạn. P2-06 bổ sung kiểm tra snapshot.

## P2-02 · Nháp của Customer

Bật cặp cờ wizard trên môi trường thử. Không cần bật Admin hay Overpass. Mỗi tài khoản được giữ 5 nháp có hiệu lực trong 30 ngày kể từ lần lưu gần nhất. Mỗi lần tạo kiểm tra hạn mức trong khóa riêng theo chủ sở hữu. Truy vấn loại ngay nháp quá hạn theo expires_at. Lần tạo kế tiếp đánh dấu EXPIRED. Không có job xóa ở phase này.

| API | Hành vi |
|---|---|
| GET /api/order-drafts | Danh sách của tôi, mới nhất trước |
| GET /api/order-drafts/{id} | Đọc nội dung, phiên bản và thời hạn |
| POST /api/order-drafts | Gửi id UUID, version và body. Version 0 tạo mới, cập nhật dùng version đã nhận |
| DELETE /api/order-drafts/{id}?version=N | Đánh dấu DISCARDED, giữ bản ghi |

Chủ sở hữu lấy từ phiên đăng nhập, cùng user_id với Order. Nháp của người khác hoặc hết hiệu lực trả 404. Version nháp hoặc catalogVersion cũ trả 409. FE giữ nội dung chưa lưu để đối chiếu. Lưu khi chuyển từ vùng đã xác nhận sang chọn đối tượng, thêm hoặc bỏ đối tượng, xác nhận và sau 2 giây ngừng nhập. Hình đang vẽ chưa thêm nằm trong phiên trình duyệt.

Body gồm area, objects, step, catalogVersion. WHOLE_AREA đứng riêng và tham chiếu biên area bằng geometry null. Tự vẽ lưu Polygon WGS84 theo thứ tự kinh độ, vĩ độ. OBJECTS cho phép chưa trả lời hết. READY kiểm tra tên, mô tả OTHER và các trường bắt buộc. READY vẫn là nháp. Không gửi sang dịch vụ, tạo đơn, chuyển dữ liệu localStorage hoặc thay đổi thanh toán. Tắt cờ FE trước BE để quay lại quy trình cũ, giữ nguyên dữ liệu.

## P2-03 · Chỉnh hình, kiểm tra quan hệ và xác nhận

Bật cùng cặp cờ wizard của P2-02. Bảng order_draft_object_origins lưu hình và loại đầu tiên theo khóa (draft_id, object_id), cùng split_from khi tách. Migration lấy hình hiện tại làm gốc cho nháp P2-02 còn hiệu lực, bỏ qua mã đã lưu. Các lần chỉnh tiếp theo giữ bản gốc. Không lưu lịch sử Undo/Redo vào DB.

POST /api/order-drafts/{id}/objects/validate?version=N đọc đúng nháp đã lưu của Customer và trả zones, pairs, split. Thêm splitId, axis=X hoặc Y và percent=1..99 để xem trước đường cắt. Dùng axis=PARTS để tách từng mảnh MultiPolygon. Preview không tăng version. Sau khi chấp nhận, FE thay đối tượng bằng các mã mới có splitFrom rồi gọi API lưu nháp hiện tại. BE kiểm tra hợp các phần và diện tích chồng ngay trên hình gốc đã lưu. Chỉ cho phép sai số tương đối tối đa 1e-8.

- Vùng mới giữ nguyên các lựa chọn. OBJECTS cho lưu hình vượt biên để sửa. READY yêu cầu toàn bộ nằm trong vùng. Chạm biên không có diện tích giao được phân loại ngoài vùng. Cắt giữ lỗ và có thể tạo nhiều mảnh. Chọn giữ các mảnh, lưu, sau đó có thể tách theo mảnh. Kiểm tra diện tích tối thiểu bằng PostGIS.
- parentId dùng cho phân cấp tường minh. Cha phải bao phủ con, cấm vòng lặp. aggregate chỉ đánh dấu đối tượng đại diện tổng thể. Không tự suy ra vai trò tổng thể từ diện tích.
- Cặp cùng loại bằng nhau bị chặn. Khác loại trùng phạm vi cần giải thích. Tỷ lệ giao và IoU trả về theo thang 0–1. FE hiển thị theo phần trăm. Mỗi lý do tối đa 500 ký tự ở body.reasons, khóa là chữ ký SHA-256 của cặp, hình chuẩn hóa, loại, quan hệ và ngưỡng liên quan. BE chỉ giữ lý do còn khớp. Thay đổi tên hoặc mô tả không làm mất xác nhận.
- Bản đồ dùng để vẽ. Khung sửa chi tiết dùng tọa độ WGS84 quy đổi sang mặt phẳng hiển thị. Dữ liệu P2-03 chỉ gồm hình tự vẽ và WHOLE_AREA. Nguồn OSM thực, định danh way/relation và chuyển nguồn sau sửa phụ thuộc P2-04. Không nhận mã OSM tự khai từ trình duyệt.

## P2-04 · Tìm đối tượng từ OpenStreetMap

Bật cặp cờ wizard trong môi trường thử. Tính năng yêu cầu cả settings.osmEnabled của danh mục và OSM_OVERPASS_ENABLED của BE. Có thể tắt riêng gợi ý mà vẫn giữ quyền sửa nháp. Tab Dữ liệu bản đồ dùng cặp cờ Admin. Không cần khóa API. Chỉ BE giao tiếp với Overpass. Trình duyệt tải nền bản đồ Leaflet và hiển thị ghi công OpenStreetMap.

| API | Vai trò và mục đích |
|---|---|
| POST /api/order-drafts/{id}/object-searches | Customer tạo tác vụ trên vùng đã lưu. refresh=true yêu cầu làm mới |
| GET /api/order-drafts/{id}/object-searches/{job} | Đọc trạng thái và lọc theo type, text, minor. page bắt đầu từ 0, mỗi trang 20 |
| DELETE /api/order-drafts/{id}/object-searches/{job} | Dừng theo dõi. Không hủy truy vấn mà người khác đang dùng |
| POST /api/order-drafts/{id}/object-searches/{job}/select | Customer gửi key, version và english để chọn một ứng viên. BE dùng hình đã xác thực từ tác vụ |
| GET /api/admin/monitoring-objects/map | Thống kê cache, số lần gọi, lỗi, thời gian gần nhất và các vùng hoạt động |
| POST /api/admin/monitoring-objects/map | Chuẩn bị vùng code hoặc một ô quanh lat, lon thuộc vùng đó. refresh=true để yêu cầu làm mới |
| GET /api/admin/monitoring-objects/map/{job} | Theo dõi kết quả chuẩn bị vùng của chính Admin |

- BE dùng ô 0,01° có đệm 0,001° và truy vấn bổ sung theo tâm ô. Chuẩn hóa way và relation đa giác trước khi lọc. Lưu thuộc tính công khai cần thiết theo ô. Không lưu vùng, danh tính hay nội dung chỉnh tay của khách vào cache. Đổi danh mục thì lọc lại dữ liệu nguồn. Khi thay đổi tập tag hoặc bộ chuẩn hóa, tăng phiên bản khóa ô.
- Mỗi tác vụ thuộc một người dùng, mã nháp, chữ ký vùng và phiên bản danh mục. Tối đa 32 tác vụ trong bộ nhớ một BE, hạn 15 phút. Kết quả gắn với tiến trình, cần tìm lại sau restart. FE giữ tối đa 16 trang trong phiên của vùng đang mở. Hình đã chọn được lưu độc lập kèm osm_key và osm_fetched_at. Nếu chuyển sang tự vẽ, lưu converted_at và kiểm tra quyền vẽ. Không ghi lại gợi ý lên trường đã sửa.
- Cache RAM 30 phút, PostgreSQL 24 giờ và dự phòng đến 7 ngày. Rỗng hợp lệ giữ 15 phút. Cleanup lúc 03:00 Asia/Ho_Chi_Minh và sau ghi chỉ dọn bảng osm_geometry_cache. Giới hạn tính theo byte payload, không bao gồm chỉ mục và chi phí đối tượng JVM.
- Timeout kết nối 3 giây, truy vấn 15 giây, mỗi lần HTTP 25 giây, toàn tác vụ 45 giây. Tối đa 2 request đồng thời và 10 chờ. Chỉ thử lại một lần sau 2–4 giây cho lỗi kết nối và 500/502/503. HTTP 429 tôn trọng Retry-After. Khi không có cache, tiếp tục bằng vẽ thủ công hoặc toàn khu vực.
- Mặc định thử nghiệm OSM_OVERPASS_URL=https://overpass-api.de/api/interpreter, OSM_OVERPASS_ENABLED=true, OSM_OVERPASS_MAX_CELLS=4, OSM_OVERPASS_MAX_BYTES=8388608, OSM_OVERPASS_DAILY_LIMIT=800, OSM_CACHE_MEMORY_MB=32, OSM_CACHE_DISK_MB=200, OSM_CACHE_CLEANUP_CRON=0 0 3 * * *, OSM_CIRCUIT_BREAKER_FAILURES=5, OSM_CIRCUIT_BREAKER_SECONDS=120. Hạn mức và trạng thái ngắt mạch theo tiến trình. Cần đo lại trên hạ tầng thật trước khi mở rộng.
- Kiểm thử tự động dùng dữ liệu tổng hợp fpt-synthetic.json và máy chủ HTTP loopback. Không dùng dữ liệu thật của Customer. Tham khảo [Overpass API về area và pivot](https://dev.overpass-api.de/overpass-doc/en/full_data/area.html).

## P2-05 · Ảnh tham khảo theo đối tượng

Giữ `odms.objects.wizard-enabled` tắt nếu chưa dùng trình tạo đơn mới. Chỉ Customer sở hữu nháp còn hạn được thao tác.

| API | Hành vi |
|---|---|
| POST /api/order-drafts/{id}/references | Multipart gồm objectId, requestId (UUID cho một lần chọn ảnh, dùng lại khi thử lại) và file JPEG đã chuẩn hóa. Trả về UUID file sau khi kiểm tra S3. |
| POST /api/order-drafts | Lưu danh sách referenceIds có thứ tự trong từng đối tượng. Gỡ ID để bỏ liên kết. Cập nhật theo version cùng giao dịch với nháp. |
| GET /api/order-drafts/{id}/references/{fileId} | Đọc JPEG đang liên kết qua BE, không cache hoặc lưu URL ký tạm. |

FE kiểm tra JPG, PNG, WebP và giới hạn đầu vào, xoay theo EXIF, giới hạn cạnh dài 2560 px rồi chuyển sang JPEG. BE giải mã JPEG, mã hóa lại, tính SHA-256 và kiểm tra kích thước lưu thực tế. Mặc định 5 ảnh mỗi đối tượng, 30 ảnh mỗi nháp, 10 MB đầu vào mỗi ảnh và tổng 100 MB sau xử lý. Tối đa 3 lượt ghi đồng thời mỗi nháp. Khi tách đối tượng, khách chọn lại ảnh cho từng phần.

BE giữ chỗ trước khi ghi vào `{prefix}/staging/orders/{draftId}/objects/{objectId}/references/{fileId}.jpg`. Không gửi sang luồng media Mission. Ghi thành công nhưng chưa lưu nháp thì ảnh giữ chỗ tối đa 24 giờ trước khi đủ điều kiện dọn. Khi mất kết nối, dùng lại requestId với cùng nội dung. Lượt ghi treo quá 15 phút được giải phóng hạn mức khi có yêu cầu mới.

Khi bật wizard và cleanup chung, tiến trình quét mỗi giờ theo `odms.objects.reference-sweep-ms`. Tệp chưa liên kết hoặc đã gỡ được xét sau 24 giờ. Tệp còn gắn nháp hết hạn hoặc đã bỏ được xét trong đợt kế tiếp. Mỗi đợt xử lý tối đa một batch theo cấu hình cleanup. Xóa metadata và tạo tác vụ outbox cùng giao dịch. Worker kiểm tra lại bucket, prefix, đường dẫn và tham chiếu trước khi xóa tệp. Khi triển khai snapshot ở P2-06, ghi `order_reference_revision_links` trong giao dịch tạo revision cần giữ tệp, bỏ liên kết khi hết hạn giữ revision. P2-05 chưa sao chép tệp sang Order chính thức.

## P2-06 · Gửi đơn và lịch sử phạm vi

- Chọn một đối tượng hoặc toàn khu vực, xác nhận, chuyển sang dịch vụ. Xác nhận lại vùng đã khóa, tự chọn dịch vụ và hoàn thành checklist, điều khoản, lịch và các thông tin bắt buộc trong luồng hiện có. Từ hai đối tượng trở lên chỉ lưu nháp. Phiên chọn dịch vụ này không đọc, ghi hay xóa nháp cũ trong localStorage. Tải lại trang trước khi gửi thì mở lại nháp đã xác nhận và nhập lại phần dịch vụ.
- POST `/api/order-drafts/{id}/submit?version=…&requestId=…` nhận OrderCreateRequest. FE dùng UUID của nháp làm mã yêu cầu, mỗi nháp chỉ chuyển thành một Order. BE khóa theo chủ nháp và mã yêu cầu, đối chiếu nội dung, phiên bản và khu vực rồi gọi IOrderService.createOrder trong cùng giao dịch với V1. Cùng nội dung trả lại đơn trước, sai nội dung hoặc phiên bản cũ bị từ chối.
- `order_scope_heads` lưu ID hiện hành theo Order. Đơn chưa có lịch sử vẫn dùng thông tin khu vực cũ. Không backfill. Mỗi revision lưu vùng, điểm, cấu hình song ngữ, thông tin đối tượng, hình gốc và hình xác nhận, kết quả kiểm tra, lý do và thay đổi. Bảng liên kết giữ ảnh theo mã ổn định.
- GET `/api/orders/{order}/scope-revisions` trả danh sách. Nối `/{revision}` để lấy chi tiết, `/{revision}/compare/{base}` để so sánh, `/{revision}/references/{file}` để xem ảnh. Chỉ Customer sở hữu và Manager có quyền xem Order được đọc. Hai màn hình tải lịch sử theo yêu cầu.
- PATCH Order có sửa khu vực cần truyền baseScopeRevisionId nhận từ scopeRevisionId trong chi tiết đơn. Giữ nguyên đối tượng đã gửi, vùng mới phải chứa đối tượng đó. Khi đang yêu cầu bổ sung chỉ cho sửa vùng nếu yêu cầu là LOCATION. Thông tin liên hệ và checklist được bổ sung qua API cũ, ghi nhận lần gửi mà không nhân bản phạm vi. Chưa có nghiệp vụ cho Manager thay đổi đối tượng thay Customer.
- Sau commit, worker tìm tối đa 5 ảnh mỗi phút trong order_scope_files, sao chép vào `{prefix}/orders/{orderId}/objects/{objectId}/references/{fileId}.jpg`, kiểm tra số byte và SHA-256 trước khi chuyển nguồn đọc và đưa tệp tạm vào outbox. Lỗi giữ nguồn tạm, thử lại sau 5 phút. Không đặt lifecycle xóa tự động ở staging khi còn tham chiếu. Không sao chép giữa hai revision.
- Để tạm ngừng gửi mới, giữ ODMS_OBJECTS_SCOPE_READ_ENABLED=true, tắt cờ wizard FE rồi BE. Không xoá bảng, lịch sử hay tệp. Cờ đọc cũng cần các migration như wizard. Không tắt cả hai cờ BE khi đã có đơn theo mô hình này.

## Kiểm thử hồi quy

ObjectCatalogPostgresTest và OrderDraftPostgresTest sử dụng schema tạm tạo mới và xóa đúng schema đó. Chạy trong quy trình verify.py trên checkout sạch không có .env hoặc cấp ODMS_TEST_JDBC_URL, ODMS_TEST_DB_USER, ODMS_TEST_DB_PASSWORD riêng cho DB tạm. URL được giới hạn localhost, loại trừ cổng 5433 và chỉ chấp nhận odms_fixture_verification, odms_p2_copy, odms_p2_empty. Kiểm tra bằng role giả lập, không đăng nhập khách hàng thật.

Chạy Vitest cho OperatingConfig và CreateOrderFlow, TypeScript và ESLint cho phần thay đổi. Kiểm tra tắt cờ không gọi API mới, mở lại nháp cũ, kiểm tra vùng và yêu cầu bổ sung vẫn sử dụng đường dẫn Phase 1. Đối chiếu checksum các bảng nghiệp vụ trên bản sao và DB nguồn đọc trước khi dọn môi trường tạm.
