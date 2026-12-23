package com.example.paygenix.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import com.example.paygenix.entity.ProblemReport;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProblemReportRepository extends JpaRepository<ProblemReport, Long> {
    Slice<ProblemReport> findAllBy(Pageable pageable); // T-166: a page without a count query

    org.springframework.data.domain.Slice<ProblemReport> findByStatus(com.example.paygenix.enums.ReportStatus status,
                                                                       org.springframework.data.domain.Pageable pageable);
}
