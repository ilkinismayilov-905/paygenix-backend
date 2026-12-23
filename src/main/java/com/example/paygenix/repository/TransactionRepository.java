package com.example.paygenix.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import com.example.paygenix.entity.Transactions;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Date;

@Repository
public interface TransactionRepository extends JpaRepository<Transactions, Long> {
    Slice<Transactions> findAllBy(Pageable pageable); // T-166: a page without a count query
    Slice<Transactions> findByCreationDateBetween(Instant startDate, Instant endDate, Pageable pageable);
}
