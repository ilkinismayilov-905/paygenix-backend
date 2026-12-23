package com.example.paygenix.service;

import com.example.paygenix.admin.AdminPage;
import com.example.paygenix.exceptions.ApiException;
import com.example.paygenix.mapper.TransactionMapper;
import com.example.paygenix.dto.response.TransactionsResponse;
import com.example.paygenix.entity.Transactions;
import com.example.paygenix.exceptions.NotFoundException;
import com.example.paygenix.repository.TransactionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class TransactionService {
    private final TransactionRepository transactionRepository;
    private final TransactionMapper mapper;

    @Transactional(readOnly = true)
    public AdminPage<TransactionsResponse> getAll(int page, int size) {
        return AdminPage.of(transactionRepository.findAllBy(AdminPage.newestFirst(page, size)), mapper::toResponseList);
    }

    @Transactional(readOnly = true)
    public TransactionsResponse getByID(Long id){
        log.info("Getting transactions by ID {}", id);
        Transactions list = transactionRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Transaction not found by ID"));
        log.info("Transactions found by ID {}", id);
        return mapper.toResponse(list);
    }

    @Transactional(readOnly = true)
    public AdminPage<TransactionsResponse> getByCreationDateBetween(LocalDate startDate, LocalDate endDate, int page, int size) {
        log.info("Getting transactions between creation dates: {} and {}", startDate, endDate);

        if (startDate == null || endDate == null) {
            throw ApiException.validation("Dates must not be null");
        }

        if (endDate.isBefore(startDate)) {
            throw ApiException.validation("End date cannot be before start date");
        }

        Instant from = startDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant to   = endDate.plusDays(1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant();

        return AdminPage.of(transactionRepository.findByCreationDateBetween(from, to, AdminPage.newestFirst(page, size)),
                mapper::toResponseList);
    }


    // the column is unique: a full random UUID, since a short one would repeat and fail a transfer (T-163)
    public String generateTransactionId() {
        return "TXN-" +
                LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) +
                "-" +
                UUID.randomUUID().toString().replace("-", "").toUpperCase();
    }
}
