package com.airtribe.conduit.provider;

import com.airtribe.conduit.chat.ChatRequest;
import com.airtribe.conduit.chat.ChatResponse;
import com.airtribe.conduit.config.RoutingProperties;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

// Calls targets in order until one answers. For each target it:
//   1. waits at most the configured timeout for an answer
//   2. retries the same target with growing waits if it fails
//   3. moves to the next target in the chain once retries run out
// If every target fails, it reports that clearly to the caller.
@Component
public class FailoverService {

    // The result of a successful call: the answer, which target gave it, and whether a fallback was needed.
    public record Result(ChatResponse response, ModelRouter.Target target, boolean fallbackUsed) {
    }

    // The result of a finished stream. Pieces were already sent to the client, so there is no response object.
    public record StreamResult(ModelRouter.Target target, boolean fallbackUsed, ChatResponse.Usage usage) {
    }

    // Shared state for one stream: whether the client left, and whether any piece has been sent yet.
    // Once either is true, switching providers or retrying is no longer allowed.
    private record Progress(AtomicBoolean cancelled, AtomicBoolean started) {

        Progress(AtomicBoolean cancelled) {
            this(cancelled, new AtomicBoolean(false));
        }

        boolean stopped() {
            return cancelled.get() || started.get();
        }
    }

    private final RoutingProperties routing;

    // Each call to a provider runs on its own lightweight thread (a virtual thread).
    // That way, waiting for a slow provider does not block the rest of the gateway.
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public FailoverService(RoutingProperties routing) {
        this.routing = routing;
    }

    // Tries each target in the chain, in order, until one succeeds.
    public Result complete(List<ModelRouter.Target> chain, ChatRequest request) {
        ProviderException lastError = null;

        for (int i = 0; i < chain.size(); i++) {
            ModelRouter.Target target = chain.get(i);
            try {
                ChatResponse response = attemptWithRetries(target, request);
                // Any target after the first one in the chain means a fallback happened.
                return new Result(response, target, i > 0);
            } catch (ProviderException e) {
                lastError = e;
            }
        }

        throw new ProviderException("All providers failed. Last error: " + lastError.getMessage());
    }

    // Tries one target, retrying with a doubling wait between attempts.
    private ChatResponse attemptWithRetries(ModelRouter.Target target, ChatRequest request) {
        long waitMillis = routing.retryBackoffMillis();

        for (int attempt = 0; ; attempt++) {
            try {
                return callWithTimeout(target, request);
            } catch (ProviderException e) {
                // Out of retries for this target, so pass the failure up to try the next one.
                if (attempt >= routing.maxRetries()) {
                    throw e;
                }
                sleep(waitMillis);
                waitMillis *= 2;
            }
        }
    }

    // Calls the provider on a separate thread and stops waiting after the timeout.
    // The request names the model this target serves, so the provider answers for the right model.
    private ChatResponse callWithTimeout(ModelRouter.Target target, ChatRequest request) {
        ChatRequest forTarget = request.withModel(target.model());
        CompletableFuture<ChatResponse> future =
                CompletableFuture.supplyAsync(() -> target.provider().complete(forTarget), executor);
        try {
            return future.get(routing.timeoutMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // The provider was too slow. Cancel our waiting and report it as a failure.
            future.cancel(true);
            throw new ProviderException(target.label() + " timed out");
        } catch (ExecutionException e) {
            // The provider itself threw an error. Show its real cause, not the wrapper.
            Throwable cause = e.getCause();
            if (cause instanceof ProviderException providerError) {
                throw providerError;
            }
            throw new ProviderException(target.label() + " failed: " + cause.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException("Interrupted while waiting for " + target.label());
        }
    }

    // Streams from the first target in the chain that starts answering. Each piece goes to onChunk as it arrives.
    // Set cancelled to true when the client leaves. The next piece then stops the provider.
    public StreamResult stream(List<ModelRouter.Target> chain, ChatRequest request,
                               Consumer<String> onChunk, AtomicBoolean cancelled) {
        Progress progress = new Progress(cancelled);
        ProviderException lastError = null;

        for (int i = 0; i < chain.size(); i++) {
            ModelRouter.Target target = chain.get(i);
            try {
                ChatResponse.Usage usage = streamWithRetries(target, request, onChunk, progress);
                return new StreamResult(target, i > 0, usage);
            } catch (ProviderException e) {
                // Too late to switch once a piece was sent or the client left. Report the error as it is.
                if (progress.stopped()) {
                    throw e;
                }
                lastError = e;
            }
        }

        throw new ProviderException("All providers failed. Last error: " + lastError.getMessage());
    }

    // Tries one target, retrying with a doubling wait, but never after a piece has been sent.
    private ChatResponse.Usage streamWithRetries(ModelRouter.Target target, ChatRequest request,
                                                 Consumer<String> onChunk, Progress progress) {
        long waitMillis = routing.retryBackoffMillis();

        for (int attempt = 0; ; attempt++) {
            try {
                return streamOnce(target, request, onChunk, progress);
            } catch (ProviderException e) {
                if (progress.stopped() || attempt >= routing.maxRetries()) {
                    throw e;
                }
                sleep(waitMillis);
                waitMillis *= 2;
            }
        }
    }

    // Streams from one target. The timeout applies only to the wait for the first piece.
    // After that, the provider is trusted to finish, because switching now would mix two answers.
    private ChatResponse.Usage streamOnce(ModelRouter.Target target, ChatRequest request,
                                          Consumer<String> onChunk, Progress progress) {
        ChatRequest forTarget = request.withModel(target.model());
        // Completes when the first piece arrives, or when the call fails before any piece.
        CompletableFuture<Void> firstPiece = new CompletableFuture<>();

        Consumer<String> forwarder = piece -> {
            if (progress.cancelled().get()) {
                // Throwing stops the provider. With a real HTTP connection, leaving this loop also closes it.
                throw new ProviderException("Client cancelled the stream");
            }
            // complete() returns false if an earlier piece already arrived. It also returns false if the
            // timeout already gave up on this attempt. In that case, stop without sending anything.
            if (!firstPiece.complete(null) && firstPiece.isCompletedExceptionally()) {
                throw new ProviderException(target.label() + " timed out");
            }
            progress.started().set(true);
            onChunk.accept(piece);
        };

        CompletableFuture<ChatResponse.Usage> call =
                CompletableFuture.supplyAsync(() -> target.provider().stream(forTarget, forwarder), executor);
        // If the call ends before any piece, the wait below must find out right away, not after the timeout.
        call.whenComplete((usage, error) -> {
            if (error != null) {
                firstPiece.completeExceptionally(error);
            } else {
                firstPiece.complete(null);
            }
        });

        try {
            try {
                firstPiece.get(routing.timeoutMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // Give up only if no piece arrived in time. If one just arrived, completeExceptionally returns false.
                if (firstPiece.completeExceptionally(e)) {
                    // Cancelling interrupts the provider's thread, which stops it from generating.
                    call.cancel(true);
                    throw new ProviderException(target.label() + " timed out");
                }
            }
            return call.get();
        } catch (ExecutionException e) {
            throw asProviderException(target, e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException("Interrupted while streaming from " + target.label());
        }
    }

    // Turns whatever a failed call threw into a ProviderException, removing the future's wrapper first.
    private ProviderException asProviderException(ModelRouter.Target target, Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null
                ? error.getCause()
                : error;
        if (cause instanceof ProviderException providerError) {
            return providerError;
        }
        return new ProviderException(target.label() + " failed: " + cause.getMessage());
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException("Interrupted during retry wait");
        }
    }
}
