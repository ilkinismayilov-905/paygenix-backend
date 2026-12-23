package com.example.paygenix.service;

import org.junit.jupiter.api.Test;

import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

// T-163: the column is unique, so a repeated id fails a transfer. Six hex digits repeat within a few thousand a day.
class TransactionIdTest {

    private final TransactionService service = new TransactionService(null, null);

    @Test
    void transferIdsDoNotRepeatAndFitTheColumn() {
        int many = 50_000;
        assertThat(IntStream.range(0, many).mapToObj(i -> service.generateTransactionId()).collect(Collectors.toSet()))
                .hasSize(many)
                .allSatisfy(id -> assertThat(id).matches("TXN-\\d{8}-[0-9A-F]{32}").hasSizeLessThanOrEqualTo(50));
    }
}
