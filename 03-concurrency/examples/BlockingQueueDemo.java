import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class BlockingQueueDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        // 1) 容量边界：有界队列满了以后 offer 立即返回 false
        BlockingQueue<Integer> bounded = new ArrayBlockingQueue<>(2);
        check(bounded.offer(1) && bounded.offer(2), "入队应成功");
        check(!bounded.offer(3), "队列满时 offer 应立即失败");
        check(bounded.remainingCapacity() == 0, "剩余容量应为 0");
        check(!bounded.offer(3, 100, TimeUnit.MILLISECONDS), "队列满时带超时 offer 应超时返回 false");
        check(bounded.poll() == 1, "poll 应按 FIFO 取出");
        check(bounded.offer(3), "腾出空间后应可入队");

        // 2) poll 超时：空队列 poll 带超时返回 null，不无限阻塞
        BlockingQueue<Integer> empty = new LinkedBlockingQueue<>();
        check(empty.poll(50, TimeUnit.MILLISECONDS) == null, "空队列 poll 超时应返回 null");

        // 3) 生产者-消费者：有界队列 + 多线程，总量守恒
        BlockingQueue<Integer> queue = new ArrayBlockingQueue<>(10);
        int producers = 2, consumers = 2, itemsPerProducer = 100;
        AtomicInteger consumed = new AtomicInteger();
        CountDownLatch doneProducing = new CountDownLatch(producers);
        List<Thread> threads = new ArrayList<>();
        for (int p = 0; p < producers; p++) {
            Thread t = new Thread(() -> {
                try {
                    for (int i = 0; i < itemsPerProducer; i++) queue.put(i);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally { doneProducing.countDown(); }
            });
            threads.add(t);
            t.start();
        }
        for (int c = 0; c < consumers; c++) {
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        Integer v = queue.poll(200, TimeUnit.MILLISECONDS);
                        if (v != null) consumed.incrementAndGet();
                        else if (doneProducing.getCount() == 0 && queue.isEmpty()) return;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            threads.add(t);
            t.start();
        }
        check(doneProducing.await(10, TimeUnit.SECONDS), "生产者超时");
        for (Thread t : threads) t.join(10_000);
        check(consumed.get() == producers * itemsPerProducer, "消费总数错误: " + consumed.get());
        check(queue.isEmpty(), "队列应被消费完");

        // 4) 多生产者多消费者：同一元素只被消费一次
        BlockingQueue<Integer> shared = new LinkedBlockingQueue<>();
        int total = 1000;
        for (int i = 0; i < total; i++) shared.add(i);
        AtomicInteger received = new AtomicInteger();
        List<Thread> cs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Thread t = new Thread(() -> {
                for (Integer v = shared.poll(); v != null; v = shared.poll()) received.incrementAndGet();
            });
            cs.add(t);
            t.start();
        }
        for (Thread t : cs) t.join(5000);
        check(received.get() == total && shared.isEmpty(), "并发消费应恰好消费 total 次: " + received.get());

        // 5) PriorityBlockingQueue 按优先级而非 FIFO
        java.util.concurrent.PriorityBlockingQueue<Integer> priority =
                new java.util.concurrent.PriorityBlockingQueue<>();
        priority.add(5);
        priority.add(1);
        priority.add(3);
        check(priority.poll() == 1 && priority.poll() == 3 && priority.poll() == 5, "优先级队列顺序错误");

        System.out.println("PASS BlockingQueueDemo: bounded offer/poll timeout, producer-consumer, no lost items, priority");
    }
}