package com.ondemandmonitoring.common.exception;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public enum ErrorCode {
    INSPECTION_CORRECTION_PENDING("Complete inspection corrections before publishing the result", HttpStatus.CONFLICT),
    INSPECTION_CORRECTION_STATE_CONFLICT("Inspection correction state changed", HttpStatus.CONFLICT),
    CONTRACT_NOT_FOUND("Contract not found", HttpStatus.NOT_FOUND),
    CONTRACT_STATE_CONFLICT("Contract action is not allowed in the current state", HttpStatus.CONFLICT),
    CONTRACT_SUBMISSION_REPLACED("This signed copy was replaced; refresh the latest submission", HttpStatus.CONFLICT),
    CONTRACT_VERSION_CONFLICT("Contract was changed; refresh before continuing", HttpStatus.CONFLICT),
    CONTRACT_NOT_CONFIRMED("The manager must confirm the contract before you can pay the deposit", HttpStatus.CONFLICT),
    CONTRACT_FILE_INVALID("Upload a valid, unencrypted PDF of at most 10 MB and 500 pages", HttpStatus.BAD_REQUEST),
    CONTRACT_CANCELLATION_PENDING_PAYMENT("Reconcile pending payments before cancelling", HttpStatus.CONFLICT),
    CONTRACT_FINANCIAL_REVIEW_REQUIRED("Payment records require review before this decision", HttpStatus.CONFLICT),
    CONTRACT_CANCELLATION_MISSION_EXISTS("Use operational cancellation after Mission planning", HttpStatus.CONFLICT),
    CONTRACT_LIABILITY_BASIS_REQUIRED("Explicit customer liability and a cancellation basis are required", HttpStatus.BAD_REQUEST),
    CONTRACT_STORAGE_UNAVAILABLE("Contract document is not available in private storage", HttpStatus.SERVICE_UNAVAILABLE),


    INVALID_REQUEST("Yêu cầu không hợp lệ", HttpStatus.BAD_REQUEST),
    VALIDATION_ERROR("Dữ liệu không hợp lệ", HttpStatus.BAD_REQUEST),

    UNAUTHORIZED("Bạn chưa đăng nhập", HttpStatus.UNAUTHORIZED),
    ACCESS_DENIED("Bạn không có quyền thực hiện", HttpStatus.FORBIDDEN),

    RESOURCE_NOT_FOUND("Không tìm thấy dữ liệu", HttpStatus.NOT_FOUND),
    RESOURCE_ALREADY_EXISTS("Dữ liệu đã tồn tại", HttpStatus.CONFLICT),
    METHOD_NOT_ALLOWED("Phương thức HTTP không được hỗ trợ", HttpStatus.METHOD_NOT_ALLOWED),
    EMAIL_ALREADY_EXISTS("Email đã được đăng ký", HttpStatus.CONFLICT),
    LOCAL_IDENTITY_LINK_REQUIRED(
            "Email đã đăng ký bằng Google. Hãy đăng nhập bằng Google để thiết lập mật khẩu đăng nhập local",
            HttpStatus.CONFLICT),
    USER_NOT_FOUND("Không tìm thấy người dùng", HttpStatus.NOT_FOUND),
    IDENTITY_OWNERSHIP_CONFLICT("Danh tính đăng nhập đang liên kết không nhất quán. Vui lòng liên hệ hỗ trợ", HttpStatus.CONFLICT),
    INVALID_CREDENTIALS("Email hoặc mật khẩu không đúng", HttpStatus.UNAUTHORIZED),
    USER_NOT_CONFIRMED("Tài khoản chưa được xác thực email", HttpStatus.FORBIDDEN),
    ACCOUNT_DISABLED("Tài khoản đã bị vô hiệu hóa", HttpStatus.FORBIDDEN),
    SELF_DEACTIVATION_NOT_ALLOWED("Không thể vô hiệu hóa tài khoản của chính bạn", HttpStatus.CONFLICT),
    OTP_INVALID("Mã OTP không hợp lệ", HttpStatus.BAD_REQUEST),
    OTP_EXPIRED("Mã OTP đã hết hạn", HttpStatus.BAD_REQUEST),
    USER_ALREADY_CONFIRMED("Tài khoản đã được xác thực", HttpStatus.CONFLICT),
    PASSWORD_POLICY_VIOLATED("Mật khẩu không đáp ứng chính sách bảo mật", HttpStatus.BAD_REQUEST),
    REFRESH_TOKEN_INVALID("Refresh token không hợp lệ hoặc đã hết hạn", HttpStatus.UNAUTHORIZED),
    AUTH_PROVIDER_ERROR("Không thể kết nối nhà cung cấp xác thực", HttpStatus.BAD_GATEWAY),
    SOCIAL_EMAIL_NOT_VERIFIED("Email social chưa được xác thực", HttpStatus.UNAUTHORIZED),
    SOCIAL_PROVIDER_UNSUPPORTED("Nhà cung cấp social chưa được hỗ trợ", HttpStatus.BAD_REQUEST),

    INTERNAL_SERVER_ERROR("Lỗi hệ thống", HttpStatus.INTERNAL_SERVER_ERROR),

    /**
     * Device check criteria (admin) Error Code
     */
    DEVICE_CHECK_CRITERION_NOT_FOUND("Không tìm thấy tiêu chí kiểm tra thiết bị", HttpStatus.NOT_FOUND),
    DEVICE_CHECK_LAST_ACTIVE_CRITERION("Mỗi loại kiểm tra phải còn ít nhất một tiêu chí đang bật", HttpStatus.CONFLICT),

    /**
     * Operator busy schedule Error Code
     */
    BUSY_SCHEDULE_NOT_FOUND("Không tìm thấy lịch bận", HttpStatus.NOT_FOUND),
    BUSY_SCHEDULE_WEEKLY_LIMIT_EXCEEDED("Chỉ được đăng ký tối đa 4 buổi bận mỗi tuần (Thứ 2 - Chủ nhật)", HttpStatus.CONFLICT),
    BUSY_SCHEDULE_DUPLICATE("Buổi này đã được đăng ký bận", HttpStatus.CONFLICT),
    BUSY_SCHEDULE_MISSION_CONFLICT("Buổi này trùng với nhiệm vụ đã được phân công", HttpStatus.CONFLICT),
    STAFF_BUSY_IN_SLOT("Nhân viên đã đăng ký bận trong khung giờ này", HttpStatus.CONFLICT),
    BUSY_SCHEDULE_PAST_DATE("Không thể đăng ký hoặc thay đổi lịch bận trong quá khứ", HttpStatus.BAD_REQUEST),

    /**
     * Mission Error Code
     *
     */
    MISSION_NOT_FOUND("Mission not found", HttpStatus.NOT_FOUND),
    MISSION_TEMPLATE_NOT_FOUND("Mission template not found", HttpStatus.NOT_FOUND),
    MISSION_TEMPLATE_CHECKLIST_OVERLAP("Checklist already belongs to another mission template", HttpStatus.CONFLICT),
    EXECUTION_PLAN_REVISION_CONFLICT("Execution plan changed; refresh and retry", HttpStatus.CONFLICT),
    EXECUTION_PLAN_NOT_DRAFT("Execution plan must be DRAFT", HttpStatus.CONFLICT),
    EXECUTION_PLAN_NOT_FINALIZED("Execution plan must be FINALIZED", HttpStatus.CONFLICT),
    MISSION_ALREADY_CANCELLED("Mission is already cancelled", HttpStatus.CONFLICT),
    MISSION_CANCELLATION_NOT_ALLOWED("Mission cancellation is not allowed", HttpStatus.CONFLICT),
    RESOURCE_TIME_CONFLICT("Resource is reserved during the requested interval", HttpStatus.CONFLICT),
    MISSION_RESULT_ALREADY_APPROVED("Accepted Mission history cannot be cancelled or replaced", HttpStatus.CONFLICT),
    MISSION_PERMIT_LEAD_TIME_REQUIRED("Lịch bay bổ sung hoặc thực hiện lại phải cách thời điểm chốt kế hoạch ít nhất 7 ngày để xin giấy phép bay", HttpStatus.BAD_REQUEST),
    MISSION_PLANNING_ONLY("Planning Mission cannot enter runtime before finalize/materialization cutover", HttpStatus.CONFLICT),
    CHECKLIST_ASSIGNMENT_CROSS_ORDER("Checklist assignment must belong to the same Mission and Order", HttpStatus.CONFLICT),
    CHECKLIST_ASSIGNMENT_DUPLICATE("Checklist selection contains duplicate items", HttpStatus.CONFLICT),
    CHECKLIST_ALREADY_ASSIGNED("Checklist item is already assigned to another Mission; remove it there first", HttpStatus.CONFLICT),
    CHECKLIST_COVERAGE_INCOMPLETE("Every Order checklist item must be assigned to an effective Mission", HttpStatus.CONFLICT),
    CHECKLIST_ASSIGNMENT_NOT_FINALIZED("Mission checklist plan is not finalized", HttpStatus.CONFLICT),
    MISSION_STATUS_INVALID("Mission status is invalid for this operation", HttpStatus.CONFLICT),
    CONCURRENT_UPDATE("Resource changed during this request; refresh and retry", HttpStatus.CONFLICT),
    CHECKLIST_EXECUTION_NOT_FOUND("Checklist execution not found", HttpStatus.NOT_FOUND),
    CHECKLIST_EXECUTION_PARENT_MISMATCH("Execution does not belong to this mission", HttpStatus.FORBIDDEN),
    CHECKLIST_EXECUTION_TRANSITION_INVALID("Invalid checklist execution transition", HttpStatus.CONFLICT),
    CHECKLIST_EXECUTION_LOCKED("Checklist is locked for result review", HttpStatus.CONFLICT),
    CHECKLIST_EXECUTION_INTEGRITY_INVALID("Checklist execution does not match the order snapshot", HttpStatus.CONFLICT),
    CHECKLIST_NOT_READY("Monitoring checklist is not ready for result submission", HttpStatus.CONFLICT),
    EVIDENCE_NOT_FOUND("Checklist evidence not found", HttpStatus.NOT_FOUND),
    EVIDENCE_NOT_ELIGIBLE("Media is not eligible for checklist evidence", HttpStatus.CONFLICT),
    MEDIA_EVIDENCE_PROTECTED("Media is retained by checklist evidence history", HttpStatus.CONFLICT),
    MEDIA_UPLOAD_FAILED("File upload failed after 3 attempts", HttpStatus.BAD_GATEWAY),
    MEDIA_NOT_FOUND("Media not found", HttpStatus.NOT_FOUND),
    MEDIA_REMOVED("Lần tải trước của tệp này đã được gỡ. Hãy chọn lại tệp để bắt đầu lần tải mới.", HttpStatus.CONFLICT),
    MEDIA_DERIVATIVE_UNAVAILABLE("Bản xem trước chưa khả dụng. Vui lòng thử lại sau.", HttpStatus.CONFLICT),
    MEDIA_STORAGE_UNAVAILABLE("Hiện không thể truy cập kho lưu trữ ảnh/video. Vui lòng thử lại sau hoặc liên hệ hỗ trợ.", HttpStatus.SERVICE_UNAVAILABLE),
    MEDIA_DERIVATIVE_PROCESSING("Bản xem trước đang được xử lý. Vui lòng thử lại sau.", HttpStatus.CONFLICT),
    MEDIA_DUPLICATE_CONTENT("File này đã được tải lên cho Mission. Hãy gắn media đã có thay vì tải lại.", HttpStatus.CONFLICT),
    MEDIA_CAPTURE_TOO_OLD("Thời điểm chụp quá cũ so với thời gian thực hiện Mission.", HttpStatus.BAD_REQUEST),
    ORDER_MEDIA_QUANTITY_NOT_MET("Số ảnh/video đã giao ít hơn đơn đặt; cần nhập lý do để duyệt.", HttpStatus.CONFLICT),
    DELIVERY_SURPLUS_CONFIRMATION_REQUIRED("Confirm the selected bundle that exceeds the checklist minimum", HttpStatus.CONFLICT),
    RESULT_RETENTION_EXPIRED("Kết quả đã hết thời hạn lưu trữ.", HttpStatus.GONE),
    MEDIA_UPLOAD_NOT_ALLOWED("Media upload is not allowed", HttpStatus.CONFLICT),
    MEDIA_UPLOAD_ATTEMPT_INVALID("Media upload attempt is invalid", HttpStatus.CONFLICT),
    MEDIA_IDEMPOTENCY_CONFLICT("Local media ID conflicts with existing metadata", HttpStatus.CONFLICT),
    MEDIA_PROBE_INVALID("Media probe payload is invalid", HttpStatus.BAD_REQUEST),
    MEDIA_PROBE_FAILED("Media storage round-trip probe failed", HttpStatus.BAD_GATEWAY),
    WEATHER_PROVIDER_UNAVAILABLE("Hiện chưa thể tải dự báo thời tiết", HttpStatus.BAD_GATEWAY),
    /**
     * Service & DeliverableType Error Codes
     */
    SERVICE_IN_USE("Dịch vụ đã có đơn hàng hoặc dữ liệu liên quan nên không thể xóa. Bạn có thể tạm ngừng kích hoạt dịch vụ thay thế.", HttpStatus.CONFLICT),
    SERVICE_NOT_FOUND("Service not found", HttpStatus.NOT_FOUND),
    ORDER_CHECKLIST_LOCKED("Order checklist snapshot is immutable", HttpStatus.CONFLICT),
    ORDER_CHECKLIST_EDIT_LOCKED("Order checklist can no longer be edited", HttpStatus.CONFLICT),
    ORDER_CHECKLIST_REVISION_CONFLICT("Order checklist was modified by another request. Reload and retry.", HttpStatus.CONFLICT),
    ORDER_CHECKLIST_REQUIRED_MISSING("A required service checklist cannot be removed from the order", HttpStatus.CONFLICT),
    ORDER_CHECKLIST_TEMPLATE_CHANGED("Service checklist changed; refresh requirements and retry", HttpStatus.CONFLICT),
    ORDER_CHECKLIST_REVIEW_INVALID("Order checklist review is incomplete or invalid", HttpStatus.CONFLICT),
    ORDER_REVIEW_INCOMPLETE("Order does not meet the approval criteria", HttpStatus.CONFLICT),
    QUOTE_NOT_FOUND("Quote not found", HttpStatus.NOT_FOUND),
    QUOTE_NOT_CURRENT("Quote is no longer current", HttpStatus.CONFLICT),
    QUOTE_NOT_APPROVED("Only an approved quote can be accepted", HttpStatus.CONFLICT),
    QUOTE_PRICING_INVALID("Quote pricing is invalid", HttpStatus.BAD_REQUEST),
    PRICING_POLICY_NOT_FOUND("No active pricing policy is available", HttpStatus.CONFLICT),
    PRICING_RULE_NOT_FOUND("Required pricing rule was not found", HttpStatus.CONFLICT),
    PRICING_CALCULATION_FAILED("System pricing calculation failed", HttpStatus.CONFLICT),
    PRICING_ADJUSTMENT_REASON_REQUIRED("A pricing adjustment reason of at least 10 characters is required", HttpStatus.BAD_REQUEST),
    PRICING_SELF_APPROVAL_NOT_ALLOWED("A manager cannot approve their own pricing adjustment", HttpStatus.FORBIDDEN),
    PRICING_OVERRIDE_EXCEEDS_LIMIT("Pricing adjustment exceeds policy limits", HttpStatus.CONFLICT),
    PRICE_BELOW_ALLOWED_MINIMUM("Final price is below the policy minimum", HttpStatus.CONFLICT),
    ZERO_PRICE_NOT_ALLOWED("Normal work cannot have a zero final price", HttpStatus.CONFLICT),
    MEDIA_PRICING_NOT_CONFIGURED("No pricing tier covers the requested extra media; ask an administrator to configure it", HttpStatus.CONFLICT),
    CUSTOM_CHECKLIST_PRICING_NOT_CONFIGURED("No pricing rule is configured for custom checklists", HttpStatus.CONFLICT),
    CUSTOM_WORK_PRICING_INCOMPLETE("Custom work pricing assessment is incomplete", HttpStatus.CONFLICT),
    STALE_PRICING_REVISION("Pricing changed; refresh before deciding", HttpStatus.CONFLICT),
    STALE_PRICING_POLICY("The pricing policy changed while you were reviewing; reload to see the new prices", HttpStatus.CONFLICT),
    CHECKLIST_GUIDANCE_INVALID("Checklist guidance is invalid", HttpStatus.BAD_REQUEST),
    CHECKLIST_GUIDANCE_INCOMPLETE("Custom checklist guidance requires complete confirmed sections", HttpStatus.CONFLICT),
    CHECKLIST_GUIDANCE_EDIT_BLOCKED("Checklist guidance cannot be edited in the current state", HttpStatus.CONFLICT),
    STALE_GUIDANCE_VERSION("Checklist guidance changed; reload before saving", HttpStatus.CONFLICT),
    QUOTE_GUIDANCE_SNAPSHOT_STALE("Quote guidance must be rebuilt from the current confirmed scope", HttpStatus.CONFLICT),
    QUOTE_HAS_UNAPPROVED_PRICING("Quote has unresolved pricing approval", HttpStatus.CONFLICT),
    INVOICE_NOT_FOUND("Invoice not found", HttpStatus.NOT_FOUND),
    INVOICE_NOT_PAYABLE("Invoice is not payable", HttpStatus.CONFLICT),
    ORDER_LEGAL_REVIEW_NOT_READY("Đơn hàng chưa hoàn tất xác minh điều kiện khu vực bay", HttpStatus.CONFLICT),
    INVOICE_ALREADY_PAID("Invoice is already paid", HttpStatus.CONFLICT),
    DEPOSIT_ALREADY_SATISFIED("Required deposit has already been paid", HttpStatus.CONFLICT),
    ACTIVE_PAYMENT_EXISTS("An active payment already exists", HttpStatus.CONFLICT),
    PAYMENT_NOT_FOUND("Payment not found", HttpStatus.NOT_FOUND),
    PAYMENT_AMOUNT_MISMATCH("Payment amount does not match the expected amount", HttpStatus.CONFLICT),
    PAYMENT_WEBHOOK_INVALID("Invalid payment webhook signature", HttpStatus.UNAUTHORIZED),
    PAYMENT_PROVIDER_ERROR("Payment provider is unavailable", HttpStatus.BAD_GATEWAY),
    MISSION_PAYMENT_REQUIRED("A Mission payment allocation and paid Deposit are required", HttpStatus.PAYMENT_REQUIRED),
    MISSION_NOT_COMPLETED("Mission must be completed", HttpStatus.CONFLICT),
    DELIVERY_NOT_READY("Delivery is not ready", HttpStatus.CONFLICT),
    RESULT_NOT_READY_FOR_REVIEW("Result is not ready for customer review", HttpStatus.CONFLICT),
    RESULT_ALREADY_ACCEPTED("Result has already been accepted", HttpStatus.CONFLICT),
    REVISION_NOT_ALLOWED("A revision cannot be requested in the current state", HttpStatus.CONFLICT),
    RESULT_REVIEW_REFRESH_REQUIRED("The result review is outdated or the request uses the legacy format; refresh the review", HttpStatus.CONFLICT),
    REVIEW_ROUND_NOT_PUBLISHED("No result review round has been published for this order yet", HttpStatus.CONFLICT),
    RESULT_REVISION_ALREADY_SUBMITTED("A revision request has already been submitted for this result round", HttpStatus.CONFLICT),
    IDEMPOTENCY_KEY_REUSED("The request key was already used with a different payload", HttpStatus.CONFLICT),
    RESULT_REVIEW_ITEM_INVALID("A selected checklist or evidence item is not part of this published result", HttpStatus.BAD_REQUEST),
    INVOICE_NOT_PAID("Invoice has not been paid", HttpStatus.PAYMENT_REQUIRED),
    DELIVERABLE_NOT_RELEASED("Original deliverables have not been released", HttpStatus.FORBIDDEN),
    MEDIA_ACCESS_DENIED("Media access is denied", HttpStatus.FORBIDDEN),
    INVALID_DELIVERY_STATE("Invalid delivery state transition", HttpStatus.CONFLICT),
    SERVICE_INACTIVE("Service is inactive", HttpStatus.CONFLICT),
    SERVICE_NOT_PRICED("Service has no priced checklists yet; ask an administrator to price its default checklists", HttpStatus.CONFLICT),
    CHECKLIST_NOT_FOUND("Checklist not found", HttpStatus.NOT_FOUND),
    CHECKLIST_ALREADY_EXISTS("Checklist content already exists", HttpStatus.CONFLICT),
    CHECKLIST_INACTIVE("Checklist is inactive", HttpStatus.CONFLICT),
    CHECKLIST_DEVICE_TYPE_ALREADY_EXISTS("Device type is already associated with this checklist", HttpStatus.CONFLICT),
    CHECKLIST_DEVICE_TYPE_NOT_FOUND("Checklist device type association not found", HttpStatus.NOT_FOUND),
    SERVICE_CHECKLIST_NOT_FOUND("Service checklist assignment not found", HttpStatus.NOT_FOUND),
    SERVICE_CHECKLIST_ALREADY_EXISTS("Checklist is already assigned to this service", HttpStatus.CONFLICT),
    SERVICE_IMAGE_STORAGE_ERROR("Unable to store service illustration", HttpStatus.BAD_GATEWAY),
    SERVICE_ALREADY_EXISTS("Service already exists", HttpStatus.CONFLICT),
    DELIVERABLE_TYPE_NOT_FOUND("Deliverable type not found", HttpStatus.NOT_FOUND),
    DELIVERABLE_TYPE_ALREADY_EXISTS("Deliverable type already exists", HttpStatus.CONFLICT),
    SERVICE_DELIVERABLE_ALREADY_EXISTS("Service deliverable link already exists", HttpStatus.CONFLICT),

    DEVICE_TYPE_NOT_FOUND("Device type not found", HttpStatus.NOT_FOUND),
    DEVICE_TYPE_CODE_EXISTS("Device type code already exists", HttpStatus.CONFLICT),
    DEVICE_MODEL_NOT_FOUND("Device model not found", HttpStatus.NOT_FOUND),
    DEVICE_MODEL_CODE_EXISTS("Device model code already exists", HttpStatus.CONFLICT),
    DEVICE_NOT_FOUND("Device not found", HttpStatus.NOT_FOUND),
    DEVICE_SERIAL_NUMBER_EXISTS("Device serial number already exists", HttpStatus.CONFLICT),
    DEVICE_IMAGE_STORAGE_ERROR("Unable to store device image", HttpStatus.BAD_GATEWAY),
    AI_PROVIDER_UNAVAILABLE("AI provider is unavailable", HttpStatus.BAD_GATEWAY),
    AI_RESPONSE_INVALID("AI provider returned an unreadable response", HttpStatus.BAD_GATEWAY),
    CHECKLIST_IMAGE_ASSESSMENT_DISABLED("AI image assessment is disabled", HttpStatus.CONFLICT),
    /**
     * Support Ticket Error Codes
     */
    SUPPORT_TICKET_NOT_FOUND("Support ticket not found with specified ID", HttpStatus.NOT_FOUND),
    DEVICE_NOT_AVAILABLE("Device is not available", HttpStatus.CONFLICT),
    ORDER_FEEDBACK_NOT_ELIGIBLE("Đơn hàng chưa được nghiệm thu nên chưa thể đánh giá", HttpStatus.CONFLICT),
    ORDER_FEEDBACK_ALREADY_SUBMITTED("Đơn hàng này đã được đánh giá", HttpStatus.CONFLICT);

    String message;
    HttpStatus status;
}
