package multihardcore;

import java.util.Queue;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

// サーバーのログを受け取って Discord の #コンソール 用のキューに入れる
final class ConsoleAppender extends AbstractAppender {
    // 埋め込んだ JDA 自身のログを Discord に送ると、送信のログがまた送られて止まらなくなる
    private static final String OWN_LIBRARIES = "multihardcore.shadow.";
    private static final int MAX_QUEUED = 2000;

    private final Queue<String> lines;

    private ConsoleAppender(Queue<String> lines) {
        super("MultiHardcoreDiscordConsole", null, null, true, Property.EMPTY_ARRAY);
        this.lines = lines;
    }

    static ConsoleAppender attach(Queue<String> lines) {
        ConsoleAppender appender = new ConsoleAppender(lines);
        appender.start();
        ((Logger) LogManager.getRootLogger()).addAppender(appender);
        return appender;
    }

    static void detach(ConsoleAppender appender) {
        if (appender != null) {
            ((Logger) LogManager.getRootLogger()).removeAppender(appender);
            appender.stop();
        }
    }

    @Override
    public void append(LogEvent event) {
        if (event.getLevel().isLessSpecificThan(Level.DEBUG) || event.getLoggerName().startsWith(OWN_LIBRARIES)) {
            return;
        }
        if (lines.size() >= MAX_QUEUED) {
            return;
        }
        String text = event.getMessage().getFormattedMessage();
        // 色のエスケープシーケンスを取り除く
        text = text.replaceAll("\u001B\\[[0-9;]*m", "");
        String line = "[" + event.getLevel() + "] " + text;
        if (event.getThrown() != null) {
            line += " (" + event.getThrown() + ")";
        }
        lines.add(line);
    }
}
