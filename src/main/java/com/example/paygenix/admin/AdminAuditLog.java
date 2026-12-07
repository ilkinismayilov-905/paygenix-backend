package com.example.paygenix.admin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;

/** Append-only record of a sensitive admin action (T-108). Never includes PII in {@link #toString()}. */
@Entity
@Table(name = "admin_audit_logs")
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ToString(onlyExplicitlyIncluded = true)
public class AdminAuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @ToString.Include
    private Long id;

    @Column(name = "admin_id", nullable = false, updatable = false)
    @ToString.Include
    private Long adminId;

    @Column(name = "target_user_id", nullable = false, updatable = false)
    @ToString.Include
    private Long targetUserId;

    @Column(nullable = false, updatable = false, length = 40)
    @ToString.Include
    private String action;

    @Column(name = "old_value", updatable = false)
    private String oldValue;

    @Column(name = "new_value", updatable = false)
    private String newValue;

    @Column(nullable = false, updatable = false, length = 500)
    private String reason;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
