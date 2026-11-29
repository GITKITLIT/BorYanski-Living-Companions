package dev.borya.fabric;

import com.google.gson.Gson;
import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.voice.PcmAudio;
import dev.borya.fabric.BoryaCloudAdministration.Catalog;
import dev.borya.fabric.BoryaCloudAdministration.Probe;
import dev.borya.fabric.BoryaCloudConfig.Settings;
import dev.borya.fabric.BoryaCloudConfig.Stage;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.slf4j.LoggerFactory;

/** Operator channel through a private Unix socket, optionally forwarded by OpenSSH. */
public final class BoryaCloudAdminSocket implements AutoCloseable {
    private static final Gson JSON = new Gson();
    private static final int MAX_REQUEST = 48 * 1024;
    private static final int MAX_RESPONSE = 384 * 1024;
    private static final Duration DEADLINE = Duration.ofSeconds(35);

    public enum Operation { READ, SAVE, PROBE, PREVIEW }
    public record Request(Operation operation, Settings expected, Settings draft, Stage stage,
                          boolean local, boolean clearKey, String newKey, Catalog query, Language language, long revision) {
        @Override public String toString() { return "Cloud admin " + operation; }
    }
    public record Result(Settings settings, Probe probe, String pcm, int sampleRate, long revision) {
        static Result settings(Settings settings, long revision) {
            return new Result(settings.publicView(), null, null, 0, revision);
        }
        static Result probe(Probe probe) { return new Result(null, probe, null, 0, 0); }
        static Result preview(PcmAudio audio) {
            return new Result(null, null, Base64.getEncoder().encodeToString(audio.samples()), audio.sampleRate(), 0);
        }
        public PcmAudio audio() { return new PcmAudio(sampleRate, Base64.getDecoder().decode(pcm)); }
    }

    private final Path address;
    private final ServerSocketChannel server;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS,
            new java.util.concurrent.SynchronousQueue<>(), Thread.ofPlatform().daemon().name("borya-admin-socket", 0).factory());

    static BoryaCloudAdminSocket start(String configured, Function<Request, CompletableFuture<Result>> dispatch) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        try {
            return new BoryaCloudAdminSocket(Path.of(configured), dispatch);
        } catch (IOException | RuntimeException failure) {
            LoggerFactory.getLogger(BoryaCloudAdminSocket.class).warn(
                    "Borya administration socket unavailable. Check Unix socket path and directory permissions.");
            return null;
        }
    }

    BoryaCloudAdminSocket(Path address, Function<Request, CompletableFuture<Result>> dispatch) throws IOException {
        this.address = privateAddress(address);
        server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        boolean bound = false;
        try {
            server.bind(UnixDomainSocketAddress.of(address), 4);
            bound = true;
            Files.setPosixFilePermissions(address, PosixFilePermissions.fromString("rw-------"));
        } catch (IOException | RuntimeException failure) {
            server.close();
            if (bound) {
                Files.deleteIfExists(address);
            }
            throw failure;
        }
        Thread.ofPlatform().daemon().name("borya-admin-accept").start(() -> accept(dispatch));
    }

    private static ThreadPoolExecutor workerPool(String name) {
        return new ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, new ArrayBlockingQueue<>(2),
                Thread.ofPlatform().daemon().name(name, 0).factory());
    }

    private static final class Client {
        static final ThreadPoolExecutor WORKERS = workerPool("borya-admin-client");
    }

    private static final class Timers {
        static final java.util.concurrent.ScheduledExecutorService EXECUTOR =
                Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("borya-admin-timeouts").factory());
    }

    private static Path privateAddress(Path address) throws IOException {
        if (!address.isAbsolute() || !address.normalize().equals(address) || address.getParent() == null) {
            throw new IOException("Invalid operator socket address");
        }
        var parent = address.getParent();
        var owner = parent.getFileSystem().getUserPrincipalLookupService()
                .lookupPrincipalByName(System.getProperty("user.name"));
        if (!parent.toRealPath().equals(parent) || !Files.isDirectory(parent) || !Files.getOwner(parent).equals(owner)
                || !Files.getPosixFilePermissions(parent).equals(PosixFilePermissions.fromString("rwx------"))) {
            throw new IOException("Operator socket requires a private directory");
        }
        return address;
    }

    private void accept(Function<Request, CompletableFuture<Result>> dispatch) {
        while (server.isOpen()) {
            try {
                var channel = server.accept();
                try {
                    workers.execute(() -> handle(channel, dispatch));
                } catch (RejectedExecutionException full) {
                    channel.close();
                }
            } catch (IOException failure) {
                return;
            }
        }
    }

    private static void handle(SocketChannel channel, Function<Request, CompletableFuture<Result>> dispatch) {
        var timeout = Timers.EXECUTOR.schedule(() -> closeChannel(channel), DEADLINE.toSeconds(), TimeUnit.SECONDS);
        try (channel) {
            var input = new DataInputStream(Channels.newInputStream(channel));
            var output = new DataOutputStream(Channels.newOutputStream(channel));
            try {
                var request = read(input, Request.class, MAX_REQUEST);
                var result = dispatch.apply(request).get(DEADLINE.toSeconds() - 1, TimeUnit.SECONDS);
                write(output, result, MAX_RESPONSE);
            } catch (Exception failure) {
                // Keep errors and operator input out of logs and responses.
                output.writeInt(0);
            }
        } catch (IOException ignored) {
            // The operator closed the channel or its deadline expired.
        } finally {
            timeout.cancel(false);
        }
    }

    public static CompletableFuture<Result> request(Path address, Request request) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                    var timeout = Timers.EXECUTOR.schedule(() -> closeChannel(channel), DEADLINE.toSeconds(), TimeUnit.SECONDS);
                    try {
                        if (Files.isSymbolicLink(address)) {
                            throw new IOException("Unexpected socket link");
                        }
                        channel.connect(UnixDomainSocketAddress.of(privateAddress(address)));
                        write(new DataOutputStream(Channels.newOutputStream(channel)), request, MAX_REQUEST);
                        return read(new DataInputStream(Channels.newInputStream(channel)), Result.class, MAX_RESPONSE);
                    } finally {
                        timeout.cancel(false);
                    }
                } catch (IOException | RuntimeException failure) {
                    throw new IllegalStateException("Borya administration unavailable");
                }
            }, Client.WORKERS);
        } catch (RejectedExecutionException full) {
            return CompletableFuture.failedFuture(new IllegalStateException("Borya administration queue full"));
        }
    }

    private static void write(DataOutputStream stream, Object object, int limit) throws IOException {
        byte[] bytes = JSON.toJson(object).getBytes(StandardCharsets.UTF_8);
        try {
            if (bytes.length > limit) {
                throw new IOException("Cloud administration frame too large");
            }
            stream.writeInt(bytes.length);
            stream.write(bytes);
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
    }

    private static <T> T read(DataInputStream stream, Class<T> type, int limit) throws IOException {
        int size = stream.readInt();
        if (size <= 0 || size > limit) {
            throw new IOException("Invalid administration frame");
        }
        byte[] bytes = new byte[size];
        try {
            stream.readFully(bytes);
            return java.util.Objects.requireNonNull(JSON.fromJson(new String(bytes, StandardCharsets.UTF_8), type));
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
    }

    private static void closeChannel(java.nio.channels.Channel channel) {
        try {
            channel.close();
        } catch (IOException ignored) {
        }
    }

    @Override public void close() {
        closeChannel(server);
        workers.shutdownNow();
        try {
            Files.deleteIfExists(address);
        } catch (IOException ignored) {
        }
    }
}
