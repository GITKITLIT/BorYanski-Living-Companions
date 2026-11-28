package dev.borya.companion.net;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Bounded, cancellable jobs for services that must stay off the Minecraft thread. */
public final class ProviderJobs implements AutoCloseable {
    private final ThreadPoolExecutor workers;
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();

    public ProviderJobs(String threadPrefix, int workerCount, int queueLength) {
        if (workerCount < 1 || workerCount > 16 || queueLength < 1 || queueLength > 256) {
            throw new IllegalArgumentException("Invalid provider worker or queue limit");
        }
        workers = new ThreadPoolExecutor(workerCount, workerCount, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueLength), Thread.ofPlatform().daemon().name(threadPrefix, 0).factory());
    }

    public <T> CompletableFuture<T> submit(Callable<T> work, T overloaded, T timedOut, Duration timeout) {
        long deadlineNanos = timeout.toNanos();
        if (deadlineNanos <= 0) {
            throw new IllegalArgumentException("Provider deadline must be positive");
        }
        var result = new CompletableFuture<T>();
        var task = new FutureTask<Void>(() -> {
            try {
                result.complete(work.call());
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                result.cancel(false);
            } catch (Exception error) {
                result.completeExceptionally(new IllegalStateException("Provider worker failed"));
            }
            return null;
        });
        pending.add(result);
        result.whenComplete((value, error) -> {
            pending.remove(result);
            if (result.isCancelled() || value == timedOut) {
                task.cancel(true);
                workers.remove(task);
            }
        });
        try {
            workers.execute(task);
            result.completeOnTimeout(timedOut, deadlineNanos, TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException error) {
            result.complete(overloaded);
        }
        return result;
    }

    @Override
    public void close() {
        workers.shutdownNow();
        pending.forEach(result -> result.cancel(true));
    }
}
