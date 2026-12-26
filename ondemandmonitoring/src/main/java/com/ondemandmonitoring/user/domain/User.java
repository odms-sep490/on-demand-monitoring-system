package com.ondemandmonitoring.user.domain;

import com.ondemandmonitoring.common.entity.BaseEntity;
import com.ondemandmonitoring.role.domain.Role;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.ColumnTransformer;
import java.time.OffsetDateTime;

@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "users", uniqueConstraints = {
        @UniqueConstraint(name = "uk_users_email", columnNames = "email")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User extends BaseEntity {
    @Column(name = "full_name", nullable = false, length = 100)
    private String fullName;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "role_id", nullable = false)
    private Role role;

    @Column(name = "email", nullable = false, length = 150)
    @ColumnTransformer(write = "lower(trim(?))")
    private String email;

    @Column(name = "phone_number", length = 20)
    private String phoneNumber;

    @Column(name = "email_verified", nullable = false)
    @Builder.Default
    private Boolean emailVerified = false;

    @Column(name = "avatar_s3_key", length = 500)
    private String avatarS3Key;

    @Column(name = "avatar_updated_at")
    private OffsetDateTime avatarUpdatedAt;


    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    @Column(name = "office_maintenance", nullable = false)
    @ColumnDefault("false")
    private boolean officeMaintenance;

    @Column(name = "last_login_at")
    private OffsetDateTime lastLoginAt;
}
