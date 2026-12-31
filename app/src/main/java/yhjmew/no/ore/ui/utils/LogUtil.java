package yhjmew.no.ore.ui.utils;


import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.TextUtils;
import android.text.method.ScrollingMovementMethod;
import android.util.Log;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 日志工具类
 * <p> 直接调用{@link LogUtil#i(String)}即可记录日志
 * <p> addListener后可以自动同步到目标（Textview or 文件）
 *
 */
public final class LogUtil {
    private static final String TAG = LogUtil.class.getSimpleName();

    private static final Deque<String> cache = new ArrayDeque<>();
    private static final Object lock = new Object();

    private static final CopyOnWriteArrayList<LogListener> listeners = new CopyOnWriteArrayList<>();

    private LogUtil() {
    }

    public static void i(String msg) {
        if (msg == null) msg = "";

        String time = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());

        String log = "[" + time + "] " + msg;

        synchronized (lock) {
            cache.addLast(log);
            if (cache.size() > 500) cache.pollFirst();
        }
        notifyListeners(log);
    }

    private static void notifyListeners(String log) {
        if (listeners.isEmpty()) return;

        for (LogListener listener : listeners) {
            try {
                listener.onLogUpdate(log);
            } catch (Exception e) {
                Log.e(TAG, "notify listener failed", e);
            }
        }
    }

    public static String getAllLogs() {
        StringBuilder sb = new StringBuilder();
        synchronized (lock) {
            for (String log : cache) sb.append(log).append("\n");
        }
        return sb.toString();
    }

    public static void clear() {
        synchronized (lock) {
            cache.clear();
        }
        for (LogListener listener : listeners) {
            try {
                listener.onLogClear();
            } catch (Exception e) {
                Log.e(TAG, "clear callback error", e);
            }
        }
    }

    public static void addListener(@NonNull LogListener listener) {
        if (listeners.contains(listener)) return;
        listeners.add(listener);
    }

    /*public static void removeListener(@NonNull LogListener listener) {
        listeners.remove(listener);
    }*/

    public static void removeAllListeners() {
        for (LogListener listener : listeners) listener.onListenerRemove();
        listeners.clear();
    }

    public interface LogListener {
        void onLogUpdate(String log);

        default void onLogClear() {
        }

        default void onListenerRemove() {
        }
    }


    public static class TextviewListener implements LogListener {
        private final TextView textView;
        private final int maxLines;

        private final Handler mainHandler = new Handler(Looper.getMainLooper());

        public TextviewListener(TextView textView, int maxLines) {
            this.textView = textView;
            this.maxLines = maxLines;

            if (textView.getMovementMethod() == null)
                textView.setMovementMethod(ScrollingMovementMethod.getInstance());

            String all = LogUtil.getAllLogs();
            if (Looper.myLooper() == Looper.getMainLooper()) {
                setTextTrimmed(all);
                scrollToBottom();
            } else {
                mainHandler.post(() -> {
                    setTextTrimmed(all);
                    scrollToBottom();
                });
            }
        }

        @Override
        public void onLogUpdate(String log) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                appendAndScroll(log);
            } else {
                mainHandler.post(() -> appendAndScroll(log));
            }
        }

        private void appendAndScroll(String log) {
            textView.append(log + "\n");
            trimIfNeeded();
            textView.post(this::scrollToBottom);
        }

        @Override
        public void onLogClear() {
            mainHandler.post(() -> {
                textView.setText("");
                textView.scrollTo(0, 0);
            });
        }

        private void scrollToBottom() {
            Layout layout = textView.getLayout();
            if (layout == null) return;
            int lineCount = layout.getLineCount();
            if (lineCount == 0) return;

            int contentBottom = layout.getLineBottom(lineCount - 1);
            int visibleHeight =
                    textView.getHeight() - textView.getPaddingTop() - textView.getPaddingBottom();
            int scrollY = contentBottom - visibleHeight;
            textView.scrollTo(0, Math.max(scrollY, 0));
        }

        private void setTextTrimmed(String all) {
            if (all == null || all.isEmpty()) {
                textView.setText("");
                return;
            }
            if (maxLines <= 0) {
                textView.setText(all);
                return;
            }
            String content = all.endsWith("\n") ? all.substring(0, all.length() - 1) : all;
            String[] lines = content.split("\n", -1);
            if (lines.length > maxLines) {
                int from = lines.length - maxLines;
                StringBuilder sb = new StringBuilder();
                for (int i = from; i < lines.length; i++) {
                    if (i > from) sb.append("\n");
                    sb.append(lines[i]);
                }
                textView.setText(sb.toString());
            } else {
                textView.setText(all);
            }
        }

        private void trimIfNeeded() {
            if (maxLines <= 0) return;
            if (textView.getLineCount() <= maxLines) return;

            CharSequence text = textView.getText();
            if (TextUtils.isEmpty(text)) return;

            int cut = text.length() / 2;
            int newline = text.toString().indexOf('\n', cut);
            if (newline > 0 && newline < text.length() - 1) {
                cut = newline + 1;
            }
            textView.setText(text.subSequence(cut, text.length()));
        }
    }


    @SuppressWarnings("ResultOfMethodCallIgnored")
    public static class FileLogListener implements LogListener {

        private final File logFile;
        // 26/12/31 需验证：日志量不大且每次启动删除，无需限制文件大小
        // private final long maxFileSize;
        private final Thread writerThread;
        private volatile String pending;
        private volatile boolean running = true;

        public FileLogListener(File logDir) {
            if (!logDir.exists()) logDir.mkdirs();

            this.logFile = new File(logDir, "log.txt");

            this.writerThread = new Thread(this::writeLoop, "FileLogWriter");
            this.writerThread.setDaemon(true);
            this.writerThread.start();
        }

        @Override
        public void onLogUpdate(String log) {
            pending = log + "\n";
            synchronized (this) {
                notifyAll();
            }
        }

        @Override
        public void onListenerRemove() {
            running = false;
            synchronized (this) {
                notifyAll();
            }
            try {
                writerThread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void writeLoop() {
            try (BufferedWriter w = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(logFile, true), StandardCharsets.UTF_8))) {
                while (running) {
                    String line = pending;
                    if (line == null) {
                        synchronized (this) {
                            wait(1000);
                        }
                        line = pending;
                        if (line == null) continue;
                    }
                    pending = null;
                    w.write(line);
                    w.flush();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
            }
        }
    }
}