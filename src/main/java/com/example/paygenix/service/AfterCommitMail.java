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
 * Sends a notice about a change once the change is committed: no notice for one that rolled back. It runs on its own
 * threads because Spring gives the transaction's database connection back only after every afterCommit callback has
 * returned, so a slow mail server would otherwise keep connections busy (T-154).
 * shortcut: best effort. The queue is in memory, and a failed notice is logged, not retried; the change itself stands.
 */
@Component
@Slf4j
public class AfterCommitMail {

    private static final int THREADS = 2;
    private static final int MAX_WAITING = 500;

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(THREADS, THREADS, 0, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(MAX_WAITING), Thread.ofPlatform().name("mail-", 0).factory());

    /**
     * @param what names the notice in the log, with a user id at most: never an address
     */
    public void send(String what, Runnable mail) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    executor.execute(() -> sendLogged(what, mail));
                } catch (RejectedExecutionException e) {
                    log.warn("Could not send {}: too many mails are waiting", what);
                }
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
