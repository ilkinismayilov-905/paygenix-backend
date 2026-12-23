package com.example.paygenix.service;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Sends mail on its own threads, so neither the request nor a database connection waits for the mail server (T-154).
 * shortcut: best effort. The queue is in memory, and a failed mail is logged, not retried.
 */
@Component
@Slf4j
public class BackgroundMail {

    private static final int THREADS = 2;
    private static final int MAX_WAITING = 500;

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(THREADS, THREADS, 0, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(MAX_WAITING), Thread.ofPlatform().name("mail-", 0).factory());

    /**
     * @param what names the mail in the log, with a user id at most: never an address
     */
    public void send(String what, Runnable mail) {
        try {
            executor.execute(() -> sendLogged(what, mail));
        } catch (RejectedExecutionException e) {
            log.warn("Could not send {}: too many mails are waiting", what);
        }
    }

    /**
     * For a notice about a change: sent once the change is committed, never for one that rolled back. The callback only
     * queues it, because Spring gives the transaction's connection back only after every afterCommit callback returned.
     */
    public void sendAfterCommit(String what, Runnable mail) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                send(what, mail);
            }
        });
    }

    private static void sendLogged(String what, Runnable mail) {
        try {
            mail.run();
        } catch (RuntimeException e) {
            // class name only: mail exception messages can carry the recipient address
            log.warn("Could not send {}: {}", what, e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void stop() throws InterruptedException {
        executor.shutdown();
        if (!executor.awaitTermination(20, TimeUnit.SECONDS)) {
            log.warn("Stopped with {} mails unsent", executor.shutdownNow().size());
        }
    }
}
