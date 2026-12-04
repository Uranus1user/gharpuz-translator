package com.example.gharpuztranslator;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import kotlin.Result;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.coroutines.intrinsics.IntrinsicsKt;

/**
 * Blocking bridge for calling Kotlin {@code suspend} functions from Java on a
 * background thread. Same interop pattern already proven in TranslateActivity for
 * the llama-android library, wrapped with a latch so a worker thread can wait
 * for the result.
 */
public class SuspendAwait {

    /** Invokes a suspend function with the given continuation. */
    public interface Call<T> {
        Object invoke(Continuation<T> continuation);
    }

    /**
     * Runs the suspend call and blocks until it completes.
     *
     * @throws Exception wrapping any failure reported by the suspend function
     */
    public static <T> T await(Call<T> call) throws Exception {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Object> valueRef = new AtomicReference<>();
        final AtomicReference<Throwable> errorRef = new AtomicReference<>();

        Continuation<T> continuation = new Continuation<T>() {
            @Override
            public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }

            @Override
            public void resumeWith(Object result) {
                if (result instanceof Result.Failure) {
                    errorRef.set(((Result.Failure) result).exception);
                } else {
                    valueRef.set(result);
                }
                latch.countDown();
            }
        };

        Object result = call.invoke(continuation);
        if (result != IntrinsicsKt.getCOROUTINE_SUSPENDED()) {
            if (result instanceof Result.Failure) {
                throw new Exception(((Result.Failure) result).exception);
            }
            @SuppressWarnings("unchecked")
            T value = (T) result;
            return value;
        }
        latch.await();
        Throwable error = errorRef.get();
        if (error != null) {
            throw new Exception(error);
        }
        @SuppressWarnings("unchecked")
        T value = (T) valueRef.get();
        return value;
    }
}
