package com.linkprobe.service;

import com.linkprobe.config.ProbeProperties;
import com.linkprobe.domain.ProbeModels.ProbeResult;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 原生 TCP 探测器：只建立并关闭 Socket，不发送 HTTP、TLS 或数据库协议报文。 */
@Component
public class TcpProber {
    /** 隔离 DNS 解析调用，统一处理解析失败、慢解析和多地址回退。 */
    @FunctionalInterface
    interface AddressResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final ThreadPoolExecutor dnsExecutor;
    private final AddressResolver resolver;
    private final LongSupplier clock;

    @Autowired
    public TcpProber(ProbeProperties properties) {
        this(properties, InetAddress::getAllByName, System::nanoTime);
    }

    TcpProber(ProbeProperties properties, AddressResolver resolver, LongSupplier clock) {
        this.resolver = resolver;
        this.clock = clock;
        // 原生 DNS 可能忽略中断，因此独立限制线程和队列，防止慢解析无限占用资源。
        this.dnsExecutor = new ThreadPoolExecutor(properties.dnsConcurrency(), properties.dnsConcurrency(),
                0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(properties.concurrency()),
                Thread.ofPlatform().daemon().name("probe-dns-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());
    }

    /** DNS 等待、解析及多个 IP 的建连共享单个目标的超时预算，队列等待不计入。 */
    public ProbeResult probe(String host, int port, int timeoutMs) {
        long start = clock.getAsLong();
        long deadline = start + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        Future<InetAddress[]> dnsFuture = null;
        String resolvedIp = null;
        try {
            dnsFuture = dnsExecutor.submit(() -> resolver.resolve(host));
            // 不在探测线程中同步解析域名，否则 Socket 的连接超时约束不了 DNS 耗时。
            InetAddress[] addresses = dnsFuture.get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (addresses.length == 0) return result("DNS_ERROR", null, start, "No address found");
            String lastOutcome = "NETWORK_ERROR";
            String lastMessage = "TCP connection failed";
            for (int i = 0; i < addresses.length; i++) {
                var address = addresses[i];
                resolvedIp = address.getHostAddress();
                // 给剩余地址分配剩余预算，避免第一个不可达地址耗尽所有后续尝试机会。
                long budget = remaining(deadline) / (addresses.length - i);
                int connectMs = (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(budget));
                try (Socket socket = new Socket()) {
                    // 使用已解析的 InetAddress 避免重复 DNS；无论成功失败都关闭 Socket。
                    socket.connect(new InetSocketAddress(address, port), connectMs);
                    return result("OPEN", resolvedIp, start, null);
                } catch (SocketTimeoutException ex) {
                    lastOutcome = "TIMEOUT";
                    lastMessage = "TCP connect timed out";
                } catch (ConnectException ex) {
                    // 通常表示连接拒绝；操作系统也可能把其他建连错误归入此异常。
                    lastOutcome = "REFUSED";
                    lastMessage = "TCP connection could not be established";
                } catch (IOException ex) {
                    lastOutcome = "NETWORK_ERROR";
                    lastMessage = "TCP network error";
                }
            }
            return result(lastOutcome, resolvedIp, start, lastMessage);
        } catch (TimeoutException ex) {
            return result("TIMEOUT", resolvedIp, start, "DNS/connect deadline exceeded");
        } catch (ExecutionException ex) {
            return result(ex.getCause() instanceof UnknownHostException ? "DNS_ERROR" : "INTERNAL_ERROR",
                    null, start, "Unable to resolve target host");
        } catch (RejectedExecutionException ex) {
            return result("DNS_BUSY", null, start, "DNS resolver capacity exhausted");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return result("INTERRUPTED", resolvedIp, start, "Probe interrupted during shutdown");
        } finally {
            if (dnsFuture != null && !dnsFuture.isDone()) {
                // 取消等待并移除尚未执行的解析；已进入原生 DNS 的调用不保证能被中断。
                dnsFuture.cancel(true);
                dnsExecutor.remove((Runnable) dnsFuture);
            }
        }
    }

    private long remaining(long deadline) throws TimeoutException {
        // 所有阶段都从同一截止时间取预算，防止每个阶段重新获得完整超时时间。
        long remaining = deadline - clock.getAsLong();
        if (remaining <= 0) throw new TimeoutException();
        return remaining;
    }

    private ProbeResult result(String outcome, String ip, long start, String error) {
        return new ProbeResult(outcome, ip, TimeUnit.NANOSECONDS.toMillis(Math.max(0, clock.getAsLong() - start)), error);
    }

    @PreDestroy
    public void close() { dnsExecutor.shutdownNow(); }
}
