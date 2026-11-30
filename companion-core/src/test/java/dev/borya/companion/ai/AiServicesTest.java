package dev.borya.companion.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import dev.borya.companion.Companion;
import dev.borya.companion.CompanionLives;
import dev.borya.companion.CompanionProfile;
import dev.borya.companion.CompanionRegistry;
import dev.borya.companion.net.ProviderHttp;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class AiServicesTest {
    private static final AiProvider.Request CHAT = new AiProvider.Request(AiProvider.Language.RU, "Reply briefly.",
            List.of(new AiProvider.Message(AiProvider.Role.USER, "Привет")), 64);

    @Test
    void cloudConsentAndCircuitBreakerPreserveLocalReplies() throws Exception {
        var cloudAttempts = new AtomicInteger();
        var cloud = stub("cloud", AiProvider.Scope.CLOUD, request -> {
            cloudAttempts.incrementAndGet();
            throw new AiProvider.Failure(AiProvider.Issue.AUTHORIZATION);
        });
        var local = stub("local", AiProvider.Scope.LOCAL, request -> reply("Яблоко"));
        try (var router = new AiRouter(1, 2, List.of(profile(cloud), profile(local)))) {
            var privateReply = router.complete(CHAT, false).get(5, TimeUnit.SECONDS);
            assertEquals(Optional.of("local"), privateReply.profileId());
            assertEquals(Optional.of(AiProvider.Issue.CLOUD_CONSENT_REQUIRED), privateReply.attempts().getFirst().issue());
            assertEquals(0, cloudAttempts.get());

            var fallback = router.complete(CHAT, true).get(5, TimeUnit.SECONDS);
            assertEquals(Optional.of("local"), fallback.profileId());
            assertEquals(Optional.of(AiProvider.Issue.AUTHORIZATION), fallback.attempts().getFirst().issue());
            var skipped = router.diagnose("cloud", true).get(5, TimeUnit.SECONDS);
            assertEquals(Optional.of(AiProvider.Issue.CIRCUIT_OPEN), skipped.attempt().issue());
            assertTrue(skipped.attempt().elapsed().isEmpty());
            assertEquals(1, cloudAttempts.get());

            var report = router.diagnose("local", false).get(5, TimeUnit.SECONDS);
            assertEquals(Optional.of(true), report.repeatedRussianFact());
            assertTrue(report.attempt().elapsed().isPresent());
            assertTrue(report.usage().isEmpty());
        }
    }

    @Test
    void httpProviderClassifiesRateLimitAndReadsOnlyReportedUsage() throws Exception {
        var handled = new AtomicInteger();
        var sentBody = new AtomicReference<String>();
        var authorization = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try {
                sentBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                if (handled.getAndIncrement() == 0) {
                    exchange.sendResponseHeaders(429, -1);
                    return;
                }
                var payload = """
                        {"choices":[{"message":{"content":"Привет"}}],"usage":{"prompt_tokens":12,"completion_tokens":3}}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, payload.length);
                exchange.getResponseBody().write(payload);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try (var http = new ProviderHttp()) {
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");
            var provider = new OpenAiCompatibleProvider(http, "local", endpoint, "fixture", () -> Optional.of("fixture-secret"),
                    Duration.ofSeconds(3), OpenAiCompatibleProvider.TokenLimit.LEGACY_TOKENS);
            var failure = assertThrows(AiProvider.Failure.class, () -> provider.complete(CHAT));
            assertEquals(AiProvider.Issue.RATE_LIMITED, failure.issue());
            var result = provider.complete(CHAT);
            assertEquals("Привет", result.text());
            assertEquals(Optional.of(new AiProvider.Usage(12, 3)), result.usage());
            assertTrue(sentBody.get().contains("\"max_tokens\":64"));
            assertEquals("Bearer fixture-secret", authorization.get());
            assertFalse(sentBody.get().contains("fixture-secret"));
            assertThrows(IllegalArgumentException.class,
                    () -> ProviderHttp.validateEndpoint(URI.create("http://example.com/v1/chat/completions")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void offlineIntentsTargetOneCompanionAndGuestsCannotExecuteThem() throws Exception {
        var registry = new CompanionRegistry(Map.of(), CompanionLives.Policy.nineLives(10), 4);
        UUID owner = UUID.randomUUID();
        var first = boundCompanion(registry, owner);
        var second = boundCompanion(registry, owner);
        var alice = new CompanionDialogue.Conversation(owner, first.id());
        var other = new CompanionDialogue.Conversation(owner, second.id());
        var actions = new AtomicInteger();
        try (var router = new AiRouter(1, 2, List.of())) {
            var dialogue = new CompanionDialogue(registry, router, Map.of());
            var old = dialogue.begin(alice, AiProvider.Language.RU, "иди за мной", false).orElseThrow();
            var current = dialogue.begin(other, AiProvider.Language.RU, "иди домой", false).orElseThrow();
            await(current);
            assertTrue(dialogue.finish(owner, old.id(), (target, intent) -> false).isEmpty());
            var turn = dialogue.finish(owner, current.id(), (target, intent) -> {
                assertEquals(other, target);
                assertEquals(CompanionDialogue.Intent.GO_HOME, intent);
                actions.incrementAndGet();
                return true;
            }).orElseThrow();
            assertEquals(CompanionDialogue.ActionStatus.PERFORMED, turn.status());
            assertTrue(dialogue.finish(owner, current.id(), (target, intent) -> false).isEmpty());
            assertTrue(dialogue.history(alice).isEmpty());

            var guest = new CompanionDialogue.Conversation(UUID.randomUUID(), second.id());
            var handle = dialogue.begin(guest, AiProvider.Language.EN, "follow me", false).orElseThrow();
            await(handle);
            var rejected = dialogue.finish(guest.playerId(), handle.id(), (target, intent) -> {
                actions.incrementAndGet();
                return true;
            }).orElseThrow();
            assertEquals(CompanionDialogue.ActionStatus.DECLINED, rejected.status());
            assertEquals(1, actions.get());
            assertEquals(List.of(turn), new CompanionDialogue(registry, router, dialogue.snapshot()).history(other));
        }
    }

    @Test
    void malformedProposalCannotExecuteAnActionAndHistoryStaysPrivate() throws Exception {
        var registry = new CompanionRegistry(Map.of(), CompanionLives.Policy.nineLives(10), 4);
        UUID owner = UUID.randomUUID();
        var companion = boundCompanion(registry, owner);
        var alice = new CompanionDialogue.Conversation(owner, companion.id());
        var guest = new CompanionDialogue.Conversation(UUID.randomUUID(), companion.id());
        var messages = new AtomicReference<List<AiProvider.Message>>();
        var local = stub("fixture", AiProvider.Scope.LOCAL, request -> {
            messages.set(request.messages());
            return reply("{\"text\":\"done\",\"intent\":\"FOLLOW_PLAYER\",\"extra\":\"unexpected\"}");
        });
        try (var router = new AiRouter(1, 2, List.of(profile(local)))) {
            var dialogue = new CompanionDialogue(registry, router, Map.of(alice, List.of(new CompanionDialogue.Turn(
                    "private detail", "Noted", CompanionDialogue.Intent.TALK, CompanionDialogue.ActionStatus.REPLIED))));
            var handle = dialogue.begin(guest, AiProvider.Language.EN, "hello", false).orElseThrow();
            await(handle);
            var turn = dialogue.finish(guest.playerId(), handle.id(), (target, intent) -> {
                throw new AssertionError("Malformed model response reached the game action handler");
            }).orElseThrow();
            assertEquals(CompanionDialogue.Intent.TALK, turn.intent());
            assertEquals(List.of(new AiProvider.Message(AiProvider.Role.USER, "hello")), messages.get());
        }
    }

    @Test
    void groupedChatKeepsCaseAndPrivateProfilesAndCannotExecuteActions() throws Exception {
        var registry = new CompanionRegistry(Map.of(), CompanionLives.Policy.nineLives(10), 4);
        UUID owner = UUID.randomUUID();
        UUID guest = UUID.randomUUID();
        var first = boundCompanion(registry, owner);
        var second = boundCompanion(registry, guest);
        assertTrue(registry.updateProfile(owner, first.id(), new CompanionProfile(first.profile().appearance(),
                new CompanionProfile.Personality(11, 22, 33, "A private character description"))));
        var requests = new java.util.concurrent.LinkedBlockingQueue<AiProvider.Request>();
        var provider = stub("fixture", AiProvider.Scope.LOCAL, request -> {
            requests.add(request);
            return reply("{\"text\":\"Done\",\"intent\":\"FOLLOW_PLAYER\"}");
        });
        try (var router = new AiRouter(1, 4, List.of(profile(provider)))) {
            var dialogue = new CompanionDialogue(registry, router, Map.of());
            var firstChat = new CompanionDialogue.Conversation(owner, first.id());
            var secondChat = new CompanionDialogue.Conversation(owner, second.id());
            var ownerTurn = dialogue.beginChat(firstChat, AiProvider.Language.RU, "БОРЯ, СЛЫШИШЬ?", false).orElseThrow();
            await(ownerTurn);
            var guestTurn = dialogue.beginChat(secondChat, AiProvider.Language.RU, "БОРЯ, СЛЫШИШЬ?", false).orElseThrow();
            await(guestTurn);
            var firstRequest = requests.remove();
            assertEquals("БОРЯ, СЛЫШИШЬ?", firstRequest.messages().getLast().text());
            assertTrue(firstRequest.instruction().contains("A private character description"));
            assertTrue(firstRequest.instruction().contains("\"kindness\":11"));
            assertFalse(requests.remove().instruction().contains("A private character description"));
            var otherSpeaker = dialogue.beginChat(new CompanionDialogue.Conversation(guest, first.id()),
                    AiProvider.Language.RU, "Привет", false).orElseThrow();
            await(otherSpeaker);
            assertFalse(requests.remove().instruction().contains("A private character description"));
            assertTrue(dialogue.finish(guest, ownerTurn.id(), (target, intent) -> false).isEmpty());
            for (var handle : List.of(ownerTurn, guestTurn)) {
                var turn = dialogue.finish(owner, handle.id(), (target, intent) -> {
                    throw new AssertionError("A chat reaction cannot execute an action");
                }).orElseThrow();
                assertEquals(CompanionDialogue.Intent.TALK, turn.intent());
            }
            assertEquals(1, dialogue.history(firstChat).size());
            assertEquals(1, dialogue.history(secondChat).size());
        }
    }

    @Test
    void modelOnlyDialogueDoesNotEmitOrRememberFallbackText() throws Exception {
        var registry = new CompanionRegistry(Map.of(), CompanionLives.Policy.nineLives(10), 4);
        UUID owner = UUID.randomUUID();
        var companion = boundCompanion(registry, owner);
        var conversation = new CompanionDialogue.Conversation(owner, companion.id());
        try (var router = new AiRouter(1, 2, List.of())) {
            var dialogue = new CompanionDialogue(registry, router, Map.of());
            var fallback = dialogue.beginChat(conversation, AiProvider.Language.EN, "Hi", false).orElseThrow();
            await(fallback);
            assertTrue(dialogue.finishModelReply(owner, fallback.id()).isEmpty());
            assertTrue(dialogue.history(conversation).isEmpty());

            router.configure(List.of(profile(stub("cloud", AiProvider.Scope.CLOUD,
                    request -> reply("{\"intent\":\"TALK\",\"text\":\"A genuine model reply.\"}")))));
            var refused = dialogue.beginChat(conversation, AiProvider.Language.EN, "Hi", false).orElseThrow();
            await(refused);
            assertTrue(dialogue.finishModelReply(owner, refused.id()).isEmpty());
            assertTrue(dialogue.history(conversation).isEmpty());

            var allowed = dialogue.beginChat(conversation, AiProvider.Language.EN, "Hi", true).orElseThrow();
            await(allowed);
            assertEquals("A genuine model reply.", dialogue.finishModelReply(owner, allowed.id()).orElseThrow().replyLine());
            assertEquals(1, dialogue.history(conversation).size());
        }
    }

    private static Companion boundCompanion(CompanionRegistry registry, UUID owner) {
        var companion = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Borya");
        assertTrue(registry.bindEntity(companion.id(), new Companion.Entity(UUID.randomUUID(), "minecraft:overworld")));
        return companion;
    }

    private static void await(CompanionDialogue.Handle handle) throws Exception {
        handle.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static AiRouter.Profile profile(AiProvider provider) {
        return new AiRouter.Profile(provider, 1, 20);
    }

    private static AiProvider.Reply reply(String text) {
        return new AiProvider.Reply(text, Optional.empty());
    }

    private static AiProvider stub(String id, AiProvider.Scope scope, Completion completion) {
        return new AiProvider() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public Scope scope() {
                return scope;
            }

            @Override
            public Reply complete(Request request) throws Failure, InterruptedException {
                return completion.reply(request);
            }
        };
    }

    @FunctionalInterface
    private interface Completion {
        AiProvider.Reply reply(AiProvider.Request request) throws AiProvider.Failure, InterruptedException;
    }
}
