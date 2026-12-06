package tv.noiro.launcher;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

/** Sends an early window and one follow-up, leaving room for the full-track translation. */
final class SubtitlePreviewQueue implements AutoCloseable {
    private static final int MAX_BATCH_CUES = 64;

    // The reader bounds the size of the extracted track. Queued windows share those cue objects.
    private final LinkedBlockingQueue<EmbeddedSubtitleReader.Result> windows = new LinkedBlockingQueue<>();
    private final Thread worker;

    SubtitlePreviewQueue(Consumer<EmbeddedSubtitleReader.Result> translate) {
        worker = new Thread(() -> {
            try {
                translate.accept(windows.take());
                translate.accept(combine(windows.take()));
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } finally {
                windows.clear();
            }
        }, "noiro-subtitle-preview");
    }

    void add(EmbeddedSubtitleReader.Result window) {
        Thread.State state = worker.getState();
        if (state == Thread.State.TERMINATED) return;
        windows.add(window);
        if (state == Thread.State.NEW) worker.start();
    }

    private EmbeddedSubtitleReader.Result combine(EmbeddedSubtitleReader.Result first) {
        List<TimedSubtitles.Cue> cues = new ArrayList<>(first.cues);
        EmbeddedSubtitleReader.Result next;
        while ((next = windows.peek()) != null && first.language.equals(next.language)
                && cues.size() + next.cues.size() <= MAX_BATCH_CUES) {
            cues.addAll(windows.remove().cues);
        }
        return cues.size() == first.cues.size() ? first : new EmbeddedSubtitleReader.Result(cues, first.language);
    }

    @Override public void close() { worker.interrupt(); }
}
