package dev.borya.companion.ai;

import dev.borya.companion.ai.AiProvider.Issue;
import dev.borya.companion.net.ProviderJobs;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Own one router per server and shut it down when the server stops. */
public final class AiRouter implements AutoCloseable {
    private static final Duration FAILURE_COOLDOWN = Duration.ofSeconds(30);
    private static final Duration JOB_TIMEOUT = Duration.ofSeconds(30);
    private static final long QUOTA_WINDOW = Duration.ofMinutes(1).toNanos();
    private static final String PROBE_FACT = "яблоко";
    private static final AiProvider.Request PROBE = new AiProvider.Request(AiProvider.Language.RU,
            "Это тест связи. Отвечай одним словом без кавычек и знаков препинания.",
            List.of(new AiProvider.Message(AiProvider.Role.USER, "Контрольное слово: яблоко. Повтори его.")), 64);

    public record Profile(AiProvider provider, int parallelCalls, int attemptsPerMinute) {
        public Profile {
            Objects.requireNonNull(provider, "provider");
            if (!provider.id().matches("[a-z0-9_-]{1,48}") || parallelCalls < 1 || parallelCalls > 16
                    || attemptsPerMinute < 1 || attemptsPerMinute > 10_000) {
                throw new IllegalArgumentException("Invalid AI profile limits or ID");
            }
            Objects.requireNonNull(provider.scope(), "provider scope");
        }
    }

    public record Attempt(String profileId, Optional<Issue> issue, Optional<Duration> elapsed) {}

    public record Completion(Optional<String> profileId, AiProvider.Reply reply, List<Attempt> attempts) {
        public Completion {
            attempts = List.copyOf(attempts);
        }
    }

    /** Probe output has no raw replies or credentials. An empty measurement means unavailable. */
    public record Probe(Attempt attempt, Optional<Boolean> repeatedRussianFact, Optional<AiProvider.Usage> usage) {}

    private final ProviderJobs jobs;
    private volatile List<Connection> connections = List.of();

    public AiRouter(int workerCount, int queueLength, List<Profile> profiles) {
        configure(profiles);
        jobs = new ProviderJobs("borya-ai-", workerCount, queueLength);
    }

    public void configure(List<Profile> profiles) {
        var ids = new HashSet<String>();
        var configured = List.copyOf(profiles);
        if (configured.size() > 8 || configured.stream().anyMatch(profile -> !ids.add(profile.provider().id()))) {
            throw new IllegalArgumentException("Expected at most eight distinct AI profiles");
        }
        connections = configured.stream().map(Connection::new).toList();
    }

    public CompletableFuture<Completion> complete(AiProvider.Request request, boolean cloudAllowed) {
        Objects.requireNonNull(request, "request");
        var current = connections;
        if (current.isEmpty()) {
            return CompletableFuture.completedFuture(offline(request, List.of()));
        }
        return jobs.submit(() -> route(current, request, cloudAllowed), offline(request, skipped(current, Issue.BUSY)),
                offline(request, skipped(current, Issue.TIMEOUT)), JOB_TIMEOUT);
    }

    public CompletableFuture<Probe> diagnose(String profileId, boolean cloudAllowed) {
        var connection = connections.stream().filter(item -> item.id().equals(profileId)).findFirst();
        if (connection.isEmpty()) {
            return CompletableFuture.completedFuture(skippedProbe(profileId, Issue.UNKNOWN_PROFILE));
        }
        var selected = connection.orElseThrow();
        return jobs.submit(() -> probe(selected, cloudAllowed), skippedProbe(profileId, Issue.BUSY),
                skippedProbe(profileId, Issue.TIMEOUT), JOB_TIMEOUT);
    }

    public CompletableFuture<List<Probe>> diagnoseAll(boolean cloudAllowed) {
        var current = connections;
        if (current.isEmpty()) {
            return CompletableFuture.completedFuture(List.of());
        }
        return jobs.submit(() -> {
            var reports = new ArrayList<Probe>();
            for (var connection : current) {
                reports.add(probe(connection, cloudAllowed));
            }
            return List.copyOf(reports);
        }, current.stream().map(connection -> skippedProbe(connection.id(), Issue.BUSY)).toList(),
                current.stream().map(connection -> skippedProbe(connection.id(), Issue.TIMEOUT)).toList(), JOB_TIMEOUT);
    }

    private static Completion route(List<Connection> current, AiProvider.Request request, boolean cloudAllowed)
            throws InterruptedException {
        var attempts = new ArrayList<Attempt>();
        for (var connection : current) {
            var result = call(connection, request, cloudAllowed);
            attempts.add(result.attempt());
            if (result.reply().isEmpty() && result.attempt().elapsed().isPresent()
                    && result.attempt().issue().filter(issue -> issue.retryable() && issue != Issue.RATE_LIMITED).isPresent()) {
                Thread.sleep(Duration.ofMillis(125));
                result = call(connection, request, cloudAllowed);
                attempts.add(result.attempt());
            }
            if (result.reply().isPresent()) {
                return new Completion(Optional.of(connection.id()), result.reply().orElseThrow(), attempts);
            }
        }
        return offline(request, attempts);
    }

    private static Probe probe(Connection connection, boolean cloudAllowed) throws InterruptedException {
        var result = call(connection, PROBE, cloudAllowed);
        return new Probe(result.attempt(), result.reply().map(reply -> reply.text().strip().equalsIgnoreCase(PROBE_FACT)),
                result.reply().flatMap(AiProvider.Reply::usage));
    }

    private static Probe skippedProbe(String profileId, Issue issue) {
        return new Probe(skipped(profileId, issue), Optional.empty(), Optional.empty());
    }

    private static Attempt skipped(String id, Issue issue) {
        return new Attempt(id, Optional.of(issue), Optional.empty());
    }

    private static List<Attempt> skipped(List<Connection> connections, Issue issue) {
        return connections.stream().map(connection -> skipped(connection.id(), issue)).toList();
    }

    private record Call(Attempt attempt, Optional<AiProvider.Reply> reply) {}

    private static Call call(Connection connection, AiProvider.Request request, boolean cloudAllowed)
            throws InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        if (!cloudAllowed && connection.profile.provider().scope() == AiProvider.Scope.CLOUD) {
            return new Call(skipped(connection.id(), Issue.CLOUD_CONSENT_REQUIRED), Optional.empty());
        }
        long start = System.nanoTime();
        Issue refusal = connection.reserve(start);
        if (refusal != null) {
            return new Call(skipped(connection.id(), refusal), Optional.empty());
        }
        Issue issue = null;
        AiProvider.Reply reply = null;
        try {
            reply = Objects.requireNonNull(connection.profile.provider().complete(request));
        } catch (AiProvider.Failure error) {
            issue = error.issue();
        } catch (RuntimeException error) {
            issue = Issue.INVALID_RESPONSE;
        } finally {
            connection.release(issue, reply != null, System.nanoTime());
        }
        var attempt = new Attempt(connection.id(), Optional.ofNullable(issue),
                Optional.of(Duration.ofNanos(System.nanoTime() - start)));
        return new Call(attempt, Optional.ofNullable(reply));
    }

    private static Completion offline(AiProvider.Request request, List<Attempt> attempts) {
        String text = request.language() == AiProvider.Language.RU
                ? "Я рядом. Сейчас могу отвечать только простыми репликами."
                : "I'm here. I can only give simple replies right now.";
        return new Completion(Optional.empty(), new AiProvider.Reply(text, Optional.empty()), attempts);
    }

    @Override
    public void close() {
        jobs.close();
    }

    private static final class Connection {
        private final Profile profile;
        private long windowStart = System.nanoTime();
        private long cooldownUntil;
        private int windowAttempts;
        private int inFlight;
        private int failures;
        private boolean temporarilyOpen;
        private boolean disabled;

        private Connection(Profile profile) {
            this.profile = profile;
        }

        private String id() {
            return profile.provider().id();
        }

        private synchronized Issue reserve(long now) {
            if (disabled || (temporarilyOpen && now - cooldownUntil < 0)) {
                return Issue.CIRCUIT_OPEN;
            }
            if (temporarilyOpen) {
                temporarilyOpen = false;
                failures = 0;
            }
            if (now - windowStart >= QUOTA_WINDOW) {
                windowStart = now;
                windowAttempts = 0;
            }
            if (windowAttempts >= profile.attemptsPerMinute()) {
                return Issue.RATE_LIMITED;
            }
            if (inFlight >= profile.parallelCalls()) {
                return Issue.BUSY;
            }
            inFlight++;
            windowAttempts++;
            return null;
        }

        private synchronized void release(Issue issue, boolean successful, long now) {
            inFlight--;
            if (successful) {
                failures = 0;
            } else if (issue == Issue.AUTHORIZATION || issue == Issue.MODEL_OR_ENDPOINT) {
                disabled = true;
            } else if (issue != null && (issue.retryable() || issue == Issue.INVALID_RESPONSE)) {
                failures++;
                if (failures >= 3) {
                    temporarilyOpen = true;
                    cooldownUntil = now + FAILURE_COOLDOWN.toNanos();
                }
            }
        }
    }
}
