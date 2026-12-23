package com.example.paygenix.service;

import com.example.paygenix.admin.AdminPage;
import org.springframework.http.HttpStatus;
import java.time.Duration;
import com.example.paygenix.repository.UserRepository;
import com.example.paygenix.exceptions.ApiException;
import com.example.paygenix.dto.request.CardRequest;
import com.example.paygenix.dto.response.ActivityItem;
import com.example.paygenix.dto.response.ActivityPage;
import com.example.paygenix.dto.response.CardResponse;
import com.example.paygenix.dto.response.IssuedCardResponse;
import com.example.paygenix.entity.Cards;
import com.example.paygenix.entity.User;
import com.example.paygenix.enums.CardNetwork;
import com.example.paygenix.enums.Currency;
import com.example.paygenix.enums.LedgerKind;
import com.example.paygenix.enums.PaymentStatus;
import com.example.paygenix.exceptions.CardHasBalanceException;
import com.example.paygenix.exceptions.NotFoundException;
import com.example.paygenix.mapper.CardConverter;
import com.example.paygenix.repository.CardRepository;
import com.example.paygenix.repository.LedgerEntryRepository;
import com.example.paygenix.repository.PaymentOnboardingRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

// Card balances are not cached: they change on every transfer/payment and must be read fresh.
@Service
@RequiredArgsConstructor
@Slf4j
public class CardService {

    public static final int MAX_ACTIVITY_PAGE = 1000;
    private static final int VALID_YEARS = 4;
    private static final int MAX_ISSUE_ATTEMPTS = 5;

    // T-156: a closed card stays in the table, so opening and closing in a loop is capped as well
    static final int MAX_OPEN_CARDS = 10;
    static final int MAX_CARDS_PER_DAY = 20;

    private final CardRepository cardRepository;
    private final UserRepository userRepository;
    private final RateLimiter rateLimiter;
    private final CardConverter converter;
    private final PanService panService;
    private final EntityManager entityManager;
    private final LedgerService ledgerService;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final PaymentOnboardingRepository paymentFlows;

    @Transactional
    public IssuedCardResponse issueCard(User owner, CardRequest request) {
        // locked, so parallel requests are counted one after another
        userRepository.findByIdForUpdate(owner.getId()).orElseThrow(() -> new NotFoundException("User not found"));
        if (cardRepository.countByOwnerId(owner.getId()) >= MAX_OPEN_CARDS) {
            throw new ApiException(HttpStatus.CONFLICT, "CARD_LIMIT", "An account can have at most " + MAX_OPEN_CARDS + " open cards");
        }
        rateLimiter.count("cards:issued:" + owner.getId(), MAX_CARDS_PER_DAY, Duration.ofDays(1),
                "CARD_ISSUE_LIMIT", "Too many new cards today, try again later");

        String pan;
        String panHmac;
        int attempts = 0;
        do {
            if (++attempts > MAX_ISSUE_ATTEMPTS) {
                throw new IllegalStateException("Could not generate a unique card number");
            }
            pan = panService.generate();
            panHmac = panService.hmac(pan);
        } while (cardRepository.existsByPanHmac(panHmac));

        Cards card = cardRepository.save(Cards.builder()
                .owner(owner)
                .last4(PanService.last4(pan))
                .panHmac(panHmac)
                .expirationDate(YearMonth.now().plusYears(VALID_YEARS).toString())
                .cardHolderName(owner.getFullname().toUpperCase(Locale.ROOT))
                .cardNetwork(CardNetwork.VISA)
                .currency(request.currency())
                .amount(BigDecimal.ZERO.setScale(2))
                .build());
        ledgerService.openCardAccount(card);
        log.info("Issued card {} for user {}", card.getId(), owner.getId());

        return new IssuedCardResponse(pan, converter.toResponse(card));
    }

    @Transactional(readOnly = true)
    public List<CardResponse> getMyCards(User owner) {
        return converter.toResponse(cardRepository.findByOwnerId(owner.getId()));
    }

    @Transactional(readOnly = true)
    public CardResponse getMyCard(User owner, Long id) {
        return converter.toResponse(findOwned(owner, id));
    }

    // cardId == null: every card of the owner; someone else's cardId just matches nothing.
    @Transactional(readOnly = true)
    public ActivityPage getMyActivity(User owner, Long cardId, int page, int size) {
        Slice<LedgerEntryRepository.ActivityRow> rows =
                ledgerEntryRepository.findActivity(owner.getId(), cardId, PageRequest.of(page, size));
        List<ActivityItem> items = rows.map(r -> new ActivityItem(r.getId(), r.getCardId(), r.getLast4(),
                r.getCounterpartyLast4(), LedgerKind.valueOf(r.getKind()), r.getAmount().toPlainString(),
                Currency.valueOf(r.getCurrency()), r.getCreatedAt())).getContent();
        return new ActivityPage(items, page, size, page < MAX_ACTIVITY_PAGE && rows.hasNext());
    }

    @Transactional(readOnly = true)
    public AdminPage<CardResponse> getAllCards(int page, int size) {
        return AdminPage.of(cardRepository.findAllBy(AdminPage.newestFirst(page, size)), converter::toResponse);
    }

    @Transactional
    public void closeCard(User owner, Long id) {
        Cards card = findOwned(owner, id);
        lockForUpdate(card); // a concurrent credit must not land on a card being closed
        // a held phone payment (T-144) may still come back to this card
        if (card.getAmount().signum() != 0
                || paymentFlows.existsByFromCardIdAndPaymentStatus(card.getId(), PaymentStatus.PROCESSING)) {
            throw new CardHasBalanceException();
        }
        card.setClosedAt(Instant.now());
        log.info("Closed card {} for user {}", id, owner.getId());
    }

    // Looks a card up by its full number (e.g. a transfer recipient) without the number ever being stored.
    @Transactional(readOnly = true)
    public Cards findByNumber(String pan) {
        if (pan == null || pan.isBlank()) {
            throw new NotFoundException("Card not found");
        }
        return cardRepository.findByPanHmac(panService.hmac(pan))
                .orElseThrow(() -> new NotFoundException("Card not found"));
    }

    /**
     * Locks the cards' rows (SELECT ... FOR UPDATE) and re-reads their balances, always in ascending id
     * order so two transfers between the same cards in opposite directions cannot deadlock.
     * Must run inside the caller's transaction; the locks are released at commit.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForUpdate(Cards... cards) {
        try {
            Arrays.stream(cards)
                    .sorted(Comparator.comparing(Cards::getId))
                    .forEach(card -> entityManager.refresh(card, LockModeType.PESSIMISTIC_WRITE));
        } catch (EntityNotFoundException closedMeanwhile) {
            throw new NotFoundException("Card not found");
        }
    }

    // Another user's card answers 404, so ids cannot be probed.
    // Someone else's or a closed card is "not found", never "forbidden": the answer must not reveal that it exists.
    public Cards findOwned(User owner, Long id) {
        return cardRepository.findByIdAndOwnerId(id, owner.getId())
                .orElseThrow(() -> new NotFoundException("Card not found"));
    }
}
