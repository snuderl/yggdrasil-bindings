package io.getunleash.engine;

import com.google.flatbuffers.FlatBufferBuilder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A lock-free pool of {@link FlatBufferBuilder}s backed by direct {@link ByteBuffer}s. Pooling the
 * builder also pools its internal scratch buffer — the bulk of the per-call allocation when
 * encoding a context message for the native engine.
 *
 * <p>A bounded {@link ConcurrentLinkedQueue} is used so that builders are shared across callers
 * rather than pinned per-thread. This avoids the native-memory overhead of {@link ThreadLocal}
 * when used with virtual threads (Project Loom), where millions of virtual threads would each pin
 * their own buffer.
 *
 * <p>When the pool is empty a fresh builder is allocated; when the pool is full the builder is
 * left for GC. Under steady state the pool converges to the number of concurrent callers.
 */
final class FlatBufferBuilderPool {

  private static final FlatBufferBuilder.ByteBufferFactory DIRECT_BB_FACTORY =
      new FlatBufferBuilder.ByteBufferFactory() {
        @Override
        public ByteBuffer newByteBuffer(int capacity) {
          return ByteBuffer.allocateDirect(capacity).order(ByteOrder.LITTLE_ENDIAN);
        }
      };

  private final ConcurrentLinkedQueue<FlatBufferBuilder> pool = new ConcurrentLinkedQueue<>();
  private final AtomicInteger size = new AtomicInteger();
  private final int initialCapacity;
  private final int maxPoolSize;

  FlatBufferBuilderPool(int initialCapacity, int maxPoolSize) {
    this.initialCapacity = initialCapacity;
    this.maxPoolSize = maxPoolSize;
  }

  FlatBufferBuilder acquire() {
    FlatBufferBuilder builder = pool.poll();
    if (builder != null) {
      size.decrementAndGet();
      builder.clear();
      return builder;
    }
    return new FlatBufferBuilder(initialCapacity, DIRECT_BB_FACTORY);
  }

  void release(FlatBufferBuilder builder) {
    if (builder == null) {
      return;
    }
    while (true) {
      int s = size.get();
      if (s >= maxPoolSize) {
        return;
      }
      if (size.compareAndSet(s, s + 1)) {
        break;
      }
    }
    pool.offer(builder);
  }
}
