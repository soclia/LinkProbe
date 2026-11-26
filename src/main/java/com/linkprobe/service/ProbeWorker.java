package com.linkprobe.service;

import com.linkprobe.config.ProbeProperties;
import com.linkprobe.domain.ProbeModels.ClaimedTarget;
import com.linkprobe.domain.ProbeModels.ProbeResult;
import com.linkprobe.persistence.ProbeRepository;
import jakarta.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 从数据库领取目标并异步执行。数据库负责持久化排队，本地信号量负责执行并发。 */
@Component
@ConditionalOnProperty(name = "probe.worker.enabled", havingValue = "true", matchIfMissing = true)
public class ProbeWorker {
    private static final Logger log = LoggerFactory.getLogger(ProbeWorker.class);
    private final ProbeRepository repository;
    private final TcpProber prober;
    private final ThreadPoolExecutor executor;
    private final Semaphore slots;
    // 每个工作器实例独立标识；配合领取次数判断结果是否仍属于当前尝试。
    private final UUID owner = UUID.randomUUID();
    // 连续调度故障只记录首次异常，恢复时再记日志，避免每 100ms 重复刷屏。
    private final AtomicBoolean storageFailed = new AtomicBoolean();
    private volatile boolean closing;

    public ProbeWorker(ProbeRepository repository, TcpProber prober, ProbeProperties properties) {
        this.repository = repository;
        this.prober = prober;
        this.slots = new Semaphore(properties.concurrency());
        this.executor = new ThreadPoolExecutor(properties.concurrency(), properties.concurrency(),
                0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(properties.concurrency()),
                Thread.ofPlatform().name("probe-worker-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());
    }

    @Scheduled(fixedDelayString = "${probe.worker.poll-ms:100}")
    public void dispatch() {
        if (closing) return;
        try {
            // 达到尝试上限的过期任务进入终态，剩余过期任务由 claimNext 重新领取。
            repository.expireExhaustedLeases();
            // 先拿执行名额，再领取数据库任务，避免任务在内存排队时就消耗租约。
            while (!closing && slots.tryAcquire()) {
                boolean submitted = false;
                try {
                    var target = repository.claimNext(owner);
                    if (target.isEmpty()) break;
                    executor.execute(() -> execute(target.get()));
                    submitted = true;
                } finally {
                    // 无任务、领取失败或线程池拒绝时都归还名额；提交成功由 execute 归还。
                    if (!submitted) slots.release();
                }
            }
            if (storageFailed.getAndSet(false)) log.info("Probe dispatcher storage connection recovered");
        } catch (RuntimeException ex) {
            if (!storageFailed.getAndSet(true)) log.error("Probe dispatcher failed; will retry automatically", ex);
        }
    }

    private void execute(ClaimedTarget target) {
        try {
            ProbeResult result;
            try {
                result = prober.probe(target.host(), target.port(), target.timeoutMs());
            } catch (RuntimeException ex) {
                log.error("Probe failed unexpectedly: task={}, target={}", target.taskId(), target.id(), ex);
                result = new ProbeResult("INTERNAL_ERROR", null, 0, "Unexpected probe failure");
            }
            if (!repository.complete(target, result)) {
                // 当前尝试已被其他消费者接管时，只丢弃旧结果，不覆盖新尝试。
                log.warn("Ignored stale result: task={}, target={}, attempt={}", target.taskId(), target.id(), target.attempts());
            }
        } catch (RuntimeException ex) {
            // 写回失败保留 RUNNING 和租约，由后续过期恢复处理，不在此处无限重试。
            log.error("Could not persist probe result; lease recovery will retry: target={}", target.id(), ex);
        } finally {
            slots.release();
        }
    }

    @PreDestroy
    public void close() {
        // 先停止领取，再等待已提交任务结束；未能完成的任务仍可通过租约恢复。
        closing = true;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException ex) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
