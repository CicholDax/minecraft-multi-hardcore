package multihardcore;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;

// Bukkit の scheduler の代わり。サーバースレッドで tick ごとに動く処理と、別スレッドで動く処理を受け持つ
final class Scheduler {
    private record Task(Runnable action, long period, long[] next) {
    }

    private final Logger logger;
    private final List<Task> tasks = new ArrayList<>();
    // ファイルの移動や Discord への送信など、時間がかかる処理を順番に流すスレッド
    private final ExecutorService async = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "MultiHardcore-async");
        thread.setDaemon(true);
        return thread;
    });
    private long tick;

    Scheduler(Logger logger) {
        this.logger = logger;
    }

    // サーバースレッドから呼ぶ（END_SERVER_TICK）
    void tick() {
        tick++;
        List<Task> due = new ArrayList<>();
        for (Iterator<Task> it = tasks.iterator(); it.hasNext(); ) {
            Task task = it.next();
            if (task.next[0] <= tick) {
                due.add(task);
                if (task.period > 0) {
                    task.next[0] = tick + task.period;
                } else {
                    it.remove();
                }
            }
        }
        for (Task task : due) {
            try {
                task.action.run();
            } catch (RuntimeException e) {
                logger.error("Scheduled task failed", e);
            }
        }
    }

    void repeat(Runnable action, long delayTicks, long periodTicks) {
        tasks.add(new Task(action, periodTicks, new long[] {tick + Math.max(1, delayTicks)}));
    }

    void later(Runnable action, long delayTicks) {
        tasks.add(new Task(action, 0, new long[] {tick + Math.max(1, delayTicks)}));
    }

    void async(Runnable action) {
        async.execute(() -> {
            try {
                action.run();
            } catch (RuntimeException e) {
                logger.error("Background task failed", e);
            }
        });
    }

    // 停止時: 残っている処理を少しだけ待つ
    void shutdown() {
        tasks.clear();
        async.shutdown();
        try {
            async.awaitTermination(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
