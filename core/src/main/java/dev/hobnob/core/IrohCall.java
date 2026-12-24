package dev.hobnob.core;

import computer.iroh.IrohException;
import computer.iroh.RecvStream;
import computer.iroh.SendStream;
import kotlin.ResultKt;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.ContinuationInterceptor;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.coroutines.intrinsics.IntrinsicsKt;
import kotlin.jvm.functions.Function2;
import kotlinx.coroutines.Job;
import kotlinx.coroutines.JobKt;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/// A call of one of Iroh's functions that take time. Iroh's library for the JVM is made for Kotlin's
/// coroutines; this makes a call of one that a Java thread can wait for.
///
/// @param <T> what the call gives, which may be nothing
final class IrohCall<T> {

    private final CompletableFuture<@Nullable T> result;
    private final Job job;

    private IrohCall(CompletableFuture<@Nullable T> result, Job job) {
        this.result = result;
        this.job = job;
    }

    /// One of Iroh's functions, given all but its last argument.
    @FunctionalInterface
    interface Suspending<T> {
        @Nullable Object call(Continuation<T> continuation) throws Exception;
    }

    @SuppressWarnings("unchecked")
    static <T> IrohCall<T> start(Suspending<T> function) throws Exception {
        var result = new CompletableFuture<@Nullable T>();
        var job = JobKt.Job((Job) null);
        CoroutineContext context = OnVirtualThreads.INSTANCE.plus(job);
        Object immediate = function.call(new Continuation<T>() {
            @Override public CoroutineContext getContext() { return context; }
            @Override public void resumeWith(Object outcome) {
                try {
                    ResultKt.throwOnFailure(outcome);
                    result.complete((T) outcome);
                } catch (Throwable failed) {
                    result.completeExceptionally(failed);
                } finally {
                    job.complete();
                }
            }
        });
        if (!IntrinsicsKt.getCOROUTINE_SUSPENDED().equals(immediate)) result.complete((T) immediate);
        return new IrohCall<>(result, job);
    }

    /// Starts `function` and waits for its result, but gives up on it after `atMost`.
    static <T> @Nullable T await(Suspending<T> function, Duration atMost) throws Exception {
        IrohCall<T> call = start(function);
        try {
            return call.await(atMost);
        } catch (TimeoutException | InterruptedException givenUp) {
            call.abandon();
            throw givenUp;
        }
    }

    /// Starts `function` and waits for its result.
    static <T> @Nullable T await(Suspending<T> function) throws Exception {
        IrohCall<T> call = start(function);
        try {
            return call.await();
        } catch (InterruptedException givenUp) {
            call.abandon();
            throw givenUp;
        }
    }

    /// Waits for the result. After a [TimeoutException] the call still goes on, and can be waited for again.
    @Nullable T await(Duration atMost) throws Exception {
        try {
            return result.get(atMost.toNanos(), TimeUnit.NANOSECONDS);
        } catch (ExecutionException failed) {
            throw causeOf(failed);
        }
    }

    @Nullable T await() throws Exception {
        try {
            return result.get();
        } catch (ExecutionException failed) {
            throw causeOf(failed);
        }
    }

    /// Has `then` run with the result once it is there, and not when the call fails.
    void whenThere(Consumer<@Nullable T> then) {
        var _ = result.whenComplete((there, failed) -> { if (failed == null) then.accept(there); });
    }

    /// Ends the call, if it still goes on. Whoever waits for it gets an exception, and Iroh lets go of what the call
    /// was about. When there is a result after all, it is closed if it can be, as it may be a connection.
    void abandon() {
        job.cancel((CancellationException) null);
        var _ = result.whenComplete((late, failed) -> {
            if (late instanceof AutoCloseable resource) Closing.quietly(resource);
        });
    }

    /// What `failed` says went wrong. Iroh's own exceptions have no message where Java looks for one.
    static String reason(Throwable failed) {
        String message = failed instanceof IrohException iroh ? iroh.message() : failed.getMessage();
        return message == null || message.isBlank() ? failed.getClass().getSimpleName() : message;
    }

    private static Exception causeOf(ExecutionException failed) {
        return switch (failed.getCause()) {
            case Exception cause -> cause;
            case Error error -> throw error;
            case null, default -> failed;
        };
    }

    // Kotlin's names for these have a part that javac takes for a minus, because of the types in them.
    private static final Method READ;
    private static final Method STOPPED;

    static {
        try {
            READ = RecvStream.class.getMethod("read-qim9Vi0", int.class, Continuation.class);
            STOPPED = SendStream.class.getMethod("stopped-JlBESG8", Continuation.class);
        } catch (NoSuchMethodException otherVersion) {
            throw new ExceptionInInitializerError(otherVersion);
        }
    }

    /// Up to `most` bytes from `stream`, as soon as there are some; none at its end.
    static IrohCall<byte[]> read(RecvStream stream, int most) throws Exception {
        return start(continuation -> invoke(READ, stream, most, continuation));
    }

    /// Waits until the other side wants no more of what is sent on `stream`, and gives its code for that, or nothing when it
    /// got everything.
    static IrohCall<Object> stopped(SendStream stream) throws Exception {
        return start(continuation -> invoke(STOPPED, stream, continuation));
    }

    private static @Nullable Object invoke(Method function, Object on, Object... arguments) throws Exception {
        try {
            return function.invoke(on, arguments);
        } catch (InvocationTargetException failed) {
            if (failed.getCause() instanceof Exception cause) throw cause;
            throw failed;
        }
    }

    /// Has Iroh's results handed over on a virtual thread each. They come on a thread of Iroh's own, which must
    /// not call Iroh again, as Kotlin's part of the library does when it takes the result.
    private enum OnVirtualThreads implements ContinuationInterceptor {
        INSTANCE;

        @Override public <T> Continuation<T> interceptContinuation(Continuation<? super T> continuation) {
            return new Continuation<>() {
                @Override public CoroutineContext getContext() { return continuation.getContext(); }
                @Override public void resumeWith(Object result) {
                    Thread.ofVirtual().name("hobnob-iroh-result").start(() -> continuation.resumeWith(result));
                }
            };
        }

        @Override public void releaseInterceptedContinuation(Continuation<?> continuation) {}

        @Override public CoroutineContext.Key<?> getKey() { return ContinuationInterceptor.Key; }

        @SuppressWarnings("unchecked")
        @Override public <E extends CoroutineContext.Element> @Nullable E get(CoroutineContext.Key<E> key) {
            return key.equals(ContinuationInterceptor.Key) ? (E) this : null;
        }

        @Override public CoroutineContext minusKey(CoroutineContext.Key<?> key) {
            return key.equals(ContinuationInterceptor.Key) ? EmptyCoroutineContext.INSTANCE : this;
        }

        @Override public CoroutineContext plus(CoroutineContext context) {
            return context.equals(EmptyCoroutineContext.INSTANCE) ? this : context.plus(this);
        }

        @Override public <R> R fold(R initial, Function2<? super R, ? super CoroutineContext.Element, ? extends R> operation) {
            return operation.invoke(initial, this);
        }
    }
}
