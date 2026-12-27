package com.ondemandmonitoring.order.domain;

import com.ondemandmonitoring.common.entity.BaseEntity;

import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Model;
import com.ondemandmonitoring.order.enums.OrderCancellationReason;
import com.ondemandmonitoring.order.policy.OrderPolicyAcceptance;
import com.ondemandmonitoring.service.domain.Service;
import com.ondemandmonitoring.user.domain.User;
import jakarta.persistence.*;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;

@Entity
@Table(name = "orders", indexes = {
        @jakarta.persistence.Index(name = "ix_orders_status_created", columnList = "order_status,created_at"),
        @jakarta.persistence.Index(name = "ix_orders_created", columnList = "created_at")})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Order extends BaseEntity {

    /** Kế hoạch thực hiện của đơn (trạng thái lập kế hoạch, số lần sửa, ai chốt). */
    @JsonIgnore
    @Builder.Default
    @OneToOne(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private OrderExecutionPlan executionPlan = new OrderExecutionPlan();


    /** Mã đơn hiển thị cho người dùng, không trùng nhau (ví dụ ORD-20261207-681907). */
    @Column(name = "order_code", unique = true, length = 40)
    private String orderCode;

    /** Thời điểm chụp lại (snapshot) checklist hiện hành của đơn. */
    @Column(name = "checklist_snapshot_at")
    private Instant checklistSnapshotAt;

    /** Phiên bản checklist hiện hành: 0 khi chưa chụp, 1 ở lần chụp đầu, tăng khi checklist được sửa. */
    @Builder.Default
    @Column(name = "checklist_revision", nullable = false)
    private long checklistRevision = 0;

    /** Mã chính sách giá áp dụng, giữ cố định theo đơn. Đơn cũ có thể để trống. */
    @Column(name = "pricing_policy_id", length = 36)
    private String pricingPolicyId;

    /** Phiên bản của chính sách giá nói trên. Đơn cũ có thể để trống. */
    @Column(name = "pricing_policy_version")
    private Integer pricingPolicyVersion;

    /** Khách hàng tạo đơn (cột user_id). */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User customer;

    /** Dịch vụ giám sát mà khách chọn. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "service_id")
    private Service service;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @org.hibernate.annotations.ColumnDefault("'SINGLE_SERVICE'")
    @Column(name="service_model", nullable=false, length=32, updatable=false)
    private Model serviceModel = Model.SINGLE_SERVICE;

    /** Mục đích chuyến bay (Nghị định 288/2025/NĐ-CP, Điều 4 khoản 3). */
    @Column(name = "flight_purpose", length = 200)
    private String flightPurpose;

    /** Độ cao giám sát mong muốn, đơn vị mét. */
    @Column(name = "altitude_m")
    private Double altitudeM;


    /** Tên người liên hệ tại hiện trường. */
    @Column(name = "site_contact_name", length = 120)
    private String siteContactName;

    /** Số điện thoại người liên hệ tại hiện trường. */
    @Column(name = "site_contact_phone", length = 30)
    private String siteContactPhone;

    /** Điều kiện/lưu ý ra vào hiện trường. */
    @Column(name = "access_notes", columnDefinition = "TEXT")
    private String accessNotes;

    /** Giấy phép bay và quyền giám sát do khách cung cấp. */
    @JsonIgnore
    @Builder.Default
    @OneToOne(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private OrderFlightCompliance flightCompliance = new OrderFlightCompliance();

    /** Mô tả thêm của khách về yêu cầu. */
    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    /** Bản nháp mục đích bay phía khách hàng. */
    @Column(name = "customer_flight_purpose_draft", length = 1500)
    private String customerFlightPurposeDraft;

    /** Thời điểm khách xác nhận mục đích bay. */
    @Column(name = "purpose_customer_confirmed_at")
    private Instant purposeCustomerConfirmedAt;

    /** Mục đích bay sau khi nhân viên rà soát, chỉnh sửa. */
    @Column(name = "staff_reviewed_flight_purpose", length = 1500)
    private String staffReviewedFlightPurpose;

    /** Thời điểm nhân viên rà soát mục đích bay. */
    @Column(name = "purpose_staff_reviewed_at")
    private Instant purposeStaffReviewedAt;

    /** Mã người dùng đã rà soát mục đích bay. */
    @Column(name = "purpose_staff_reviewed_by")
    private String purposeStaffReviewedBy;


    /** Địa chỉ khu vực giám sát (dạng chữ). */
    @Column(name = "address", columnDefinition = "TEXT")
    private String address;

    /** Tọa độ điểm của hiện trường (WGS84, SRID 4326). */
    @Column(name = "point", columnDefinition = "geometry(Point,4326)")
    private Point point;

    /** Vùng cần giám sát, dạng đa giác (WGS84, SRID 4326). */
    @Column(name = "target_area", columnDefinition = "geometry(Polygon,4326)")
    private Polygon targetArea;

    /** Ngày sớm nhất khách muốn thực hiện. */
    @Column(name = "preferred_date_from")
    private LocalDate preferredDateFrom;

    /** Ngày muộn nhất khách muốn thực hiện. */
    @Column(name = "preferred_date_to")
    private LocalDate preferredDateTo;

    /** Giờ bắt đầu của khung giờ khách mong muốn. */
    @Column(name = "start_time", nullable = false)
    private LocalTime startTime;

    /** Giờ kết thúc của khung giờ khách mong muốn. */
    @Column(name = "end_time", nullable = false)
    private LocalTime endTime;


    /** Số ngày lưu dữ liệu kết quả kể từ khi bàn giao. */
    @Column(name = "data_retention_days", nullable = false)
    private Integer dataRetentionDays;

    /** Thời điểm khách hết quyền truy cập kết quả = lúc bàn giao bản gốc + dataRetentionDays. */
    @Column(name = "result_expires_at")
    private Instant resultExpiresAt;

    /** Thời điểm khách chấp nhận điều khoản và cam kết bảo mật dữ liệu. */
    @Column(name = "terms_accepted_at")
    private Instant termsAcceptedAt;

    /** Bản ghi điều khoản khách đã đồng ý: phiên bản, mã băm, ngôn ngữ, người và thời điểm, nội dung. */
    @Embedded
    private OrderPolicyAcceptance policyAcceptance;

    /** Trạng thái hiện tại của đơn. */
    @Enumerated(EnumType.STRING)
    @Column(name = "order_status", nullable = false)
    private OrderStatus orderStatus;

    /** Lý do hủy đơn (theo danh mục có sẵn). */
    @Enumerated(EnumType.STRING)
    @Column(name = "cancellation_reason", length = 40)
    private OrderCancellationReason cancellationReason;

    /** Ghi chú thêm khi hủy đơn. */
    @Column(name = "cancellation_note", columnDefinition = "TEXT")
    private String cancellationNote;

    /** Thời điểm đơn bị hủy. */
    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    /** Lý do khi quản lý từ chối đơn hoặc yêu cầu bổ sung thông tin. */
    @Column(name = "reject_reason", columnDefinition = "TEXT")
    private String rejectReason;

    /** Phần thông tin mà quản lý yêu cầu khách sửa lại. */
    @Column(name = "requested_update_scope", length = 40)
    private String requestedUpdateScope;

    /** Thời điểm khách gửi lại thông tin sau khi chỉnh sửa/bổ sung. */
    @Column(name = "information_submitted_at")
    private Instant informationSubmittedAt;

    /** Quản lý đã xem xét/duyệt đơn (trống khi chưa duyệt hoặc cần duyệt lại). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "review_by")
    private User reviewBy;

    /** Thời điểm xem xét/duyệt đơn. */
    @Column(name = "review_at")
    private Instant reviewAt;

    /** Kết quả quản lý đánh giá pháp lý và tính khả thi của khu vực bay. */
    @JsonIgnore
    @Builder.Default
    @OneToOne(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private OrderFlightAreaReview flightAreaReview = new OrderFlightAreaReview();


    /** Các loại sản phẩm bàn giao khách yêu cầu, kèm yêu cầu chi tiết. */
    @Builder.Default
    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<OrderDeliverable> deliverables = new ArrayList<>();

    public OrderFlightAreaReview ensureFlightAreaReview() {
        if (flightAreaReview == null) {
            flightAreaReview = new OrderFlightAreaReview();
        }
        flightAreaReview.setOrder(this);
        return flightAreaReview;
    }

    public OrderFlightCompliance ensureFlightCompliance() {
        if (flightCompliance == null) {
            flightCompliance = new OrderFlightCompliance();
        }
        flightCompliance.setOrder(this);
        return flightCompliance;
    }

    /** Gắn ngược đơn này vào các bản ghi con trước khi lưu hoặc cập nhật. */
    @PrePersist
    @PreUpdate
    void connectFlightProfiles() {
        if (flightCompliance != null) flightCompliance.setOrder(this);
        if (flightAreaReview != null) flightAreaReview.setOrder(this);
        if (executionPlan != null) executionPlan.setOrder(this);
    }

}
