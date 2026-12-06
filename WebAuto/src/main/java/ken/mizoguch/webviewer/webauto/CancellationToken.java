package ken.mizoguch.webviewer.webauto;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cooperative cancellation token capable of waking sleeps, cancelling bound futures,
 * and firing registered abort hooks.
 */
final class CancellationToken {

    interface Handle extends AutoCloseable {
        @Override
        void close();
    }

    private static final Handle NOOP_HANDLE = () -> {
    };

    static final CancellationToken NONE = new CancellationToken(false);

    private final boolean cancellable_;
    private final AtomicBoolean cancelled_ = new AtomicBoolean(false);
    private final CountDownLatch latch_ = new CountDownLatch(1);
    private final List<Runnable> listeners_ = new ArrayList<>();
    private CompletableFuture<?> future_;

    CancellationToken() {
        this(true);
    }

    private CancellationToken(boolean cancellable) {
        cancellable_ = cancellable;
    }

    boolean isCancelled() {
        return cancelled_.get();
    }

    void checkCancelled() {
        if (cancelled_.get()) {
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"));
        }
    }

    void cancel() {
        if (!cancellable_ || !cancelled_.compareAndSet(false, true)) {
            return;
        }
        latch_.countDown();
        CompletableFuture<?> future;
        List<Runnable> snapshot;
        synchronized (this) {
            future = future_;
            future_ = null;
            snapshot = new ArrayList<>(listeners_);
            listeners_.clear();
        }
        if (future != null) {
            future.cancel(true);
        }
        for (Runnable listener : snapshot) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    Handle onCancel(Runnable listener) {
        if ((listener == null) || !cancellable_) {
            return NOOP_HANDLE;
        }
        boolean fireNow;
        synchronized (this) {
            fireNow = cancelled_.get();
            if (!fireNow) {
                listeners_.add(listener);
            }
        }
        if (fireNow) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
            }
            return NOOP_HANDLE;
        }
        return () -> {
            synchronized (this) {
                listeners_.remove(listener);
            }
        };
    }

    void bindFuture(CompletableFuture<?> future) {
        if ((future == null) || !cancellable_) {
            return;
        }
        boolean cancelNow;
        synchronized (this) {
            cancelNow = cancelled_.get();
            if (!cancelNow) {
                future_ = future;
            }
        }
        if (cancelNow) {
            future.cancel(true);
        }
    }

    void clearFuture(CompletableFuture<?> future) {
        synchronized (this) {
            if (future_ == future) {
                future_ = null;
            }
        }
    }

    void awaitMillis(long millis) {
        if (millis <= 0L) {
            checkCancelled();
            return;
        }
        if (cancellable_) {
            try {
                latch_.await(millis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                cancel();
            }
        } else {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
            }
        }
        checkCancelled();
    }
}
