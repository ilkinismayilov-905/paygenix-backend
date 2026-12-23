package com.example.paygenix.admin;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.function.Function;

// ask for page + 1 while hasNext is true
public record AdminPage<T>(List<T> items, int page, int size, boolean hasNext) {

    /** Newest rows first (ids only grow). */
    public static Pageable newestFirst(int page, int size) {
        return PageRequest.of(page, size, Sort.by("id").descending());
    }

    public static <E, T> AdminPage<T> of(Slice<E> rows, Function<List<E>, List<T>> mapper) {
        return new AdminPage<>(mapper.apply(rows.getContent()), rows.getNumber(), rows.getSize(), rows.hasNext());
    }
}
