package com.example.paygenix.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import com.example.paygenix.entity.PaymentTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, Long> {
    Slice<PaymentTransaction> findAllBy(Pageable pageable); // T-166: a page without a count query
}
