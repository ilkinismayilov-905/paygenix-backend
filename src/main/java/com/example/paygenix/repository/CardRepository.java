package com.example.paygenix.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import com.example.paygenix.entity.Cards;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface CardRepository extends JpaRepository<Cards, Long> {
    Slice<Cards> findAllBy(Pageable pageable); // T-166: a page without a count query

    Optional<Cards> findByPanHmac(String panHmac);

    // Counts closed cards too, so a closed card's number is never issued again.
    @Query(value = "SELECT EXISTS (SELECT 1 FROM cards WHERE pan_hmac = :panHmac)", nativeQuery = true)
    boolean existsByPanHmac(String panHmac);

    List<Cards> findByOwnerId(Long ownerId);

    long countByOwnerId(Long ownerId); // open cards only, like every JPA query on Cards

    Optional<Cards> findByIdAndOwnerId(Long id, Long ownerId);
}
