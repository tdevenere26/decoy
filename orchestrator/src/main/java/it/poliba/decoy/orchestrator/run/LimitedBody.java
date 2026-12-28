package it.poliba.decoy.orchestrator.run;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscriber;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/**
 * Il corpo di una risposta HTTP come testo, con un tetto ai byte accettati. L'esca può essere
 * compromessa: una risposta senza fine non deve riempire la memoria del runner. Oltre il limite si
 * annulla la ricezione, che chiude la connessione.
 */
final class LimitedBody implements BodySubscriber<String> {

    private final BodySubscriber<String> text;
    private final int maxBytes;
    private final CompletableFuture<String> body = new CompletableFuture<>();
    private volatile Flow.Subscription subscription;
    private volatile boolean cancelled;
    private long received;

    LimitedBody(HttpResponse.ResponseInfo info, int maxBytes) {
        // la codifica dei caratteri la decide il client di Java da Content-Type (UTF-8 se manca)
        this.text = HttpResponse.BodyHandlers.ofString().apply(info);
        this.maxBytes = maxBytes;
        text.getBody().whenComplete((ok, error) -> {
            if (error != null) {
                body.completeExceptionally(error);
            } else {
                body.complete(ok);
            }
        });
    }

    @Override
    public CompletionStage<String> getBody() {
        return body;
    }

    @Override
    public void onSubscribe(Flow.Subscription s) {
        subscription = s;
        if (cancelled) {
            s.cancel();
        } else {
            text.onSubscribe(s);
        }
    }

    @Override
    public void onNext(List<ByteBuffer> buffers) {
        for (ByteBuffer b : buffers) {
            received += b.remaining();
        }
        if (received > maxBytes) {
            cancel();
            body.completeExceptionally(new IOException("corpo della risposta oltre " + maxBytes + " byte"));
        } else {
            text.onNext(buffers);
        }
    }

    @Override
    public void onError(Throwable error) {
        body.completeExceptionally(error);
    }

    @Override
    public void onComplete() {
        text.onComplete();
    }

    /** Smette di ricevere e chiude la connessione. Si può chiamare da qualsiasi thread. */
    void cancel() {
        cancelled = true;
        Flow.Subscription s = subscription;
        if (s != null) {
            s.cancel();
        }
    }
}
