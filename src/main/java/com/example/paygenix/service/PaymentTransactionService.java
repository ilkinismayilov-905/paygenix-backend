package com.example.paygenix.service;

import com.example.paygenix.admin.AdminPage;
import com.example.paygenix.dto.response.PaymentTransactionResponse;
import com.example.paygenix.mapper.PaymentTransactionMapper;
import com.example.paygenix.repository.PaymentTransactionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentTransactionService {
    private final PaymentTransactionRepository paymentTransactionRepository;
    private final PaymentTransactionMapper paymentTransactionMapper;

    @Transactional(readOnly = true)
    public AdminPage<PaymentTransactionResponse> getHistory(int page, int size) {
        return AdminPage.of(paymentTransactionRepository.findAllBy(AdminPage.newestFirst(page, size)), paymentTransactionMapper::toResponseList);
    }
}
