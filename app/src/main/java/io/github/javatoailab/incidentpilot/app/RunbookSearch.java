package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.runbooks.Chunk;
import io.github.javatoailab.incidentpilot.runbooks.Chunking;
import io.github.javatoailab.incidentpilot.runbooks.Embedder;
import io.github.javatoailab.incidentpilot.runbooks.Hit;
import io.github.javatoailab.incidentpilot.runbooks.HybridSearch;
import io.github.javatoailab.incidentpilot.runbooks.IndexMismatchException;
import io.github.javatoailab.incidentpilot.runbooks.KeywordIndex;
import io.github.javatoailab.incidentpilot.runbooks.RunbookLibrary;
import io.github.javatoailab.incidentpilot.runbooks.Searcher;
import io.github.javatoailab.incidentpilot.runbooks.VectorIndex;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The runbook index inside the running application.
 *
 * <p>Built in the background after startup, so the application doesn't wait for (or fail on) the
 * embedding model. A saved index is reused when its manifest matches the current model, prefixes and
 * runbooks; otherwise it is rebuilt and saved again, like a database rebuilding an index that no longer
 * matches its table.
 */
public class RunbookSearch {

    private static final System.Logger LOG = System.getLogger(RunbookSearch.class.getName());

    public enum Mode { KEYWORD, EMBEDDING, HYBRID }

    public enum State { BUILDING, READY, FAILED }

    private final Embedder embedder;
    private final Path indexFile;
    private final Mode mode;
    private final AtomicReference<State> state = new AtomicReference<>(State.BUILDING);
    private volatile Searcher searcher;
    private volatile String detail = "not started";

    public RunbookSearch(Embedder embedder, Path indexFile, Mode mode) {
        this.embedder = embedder;
        this.indexFile = indexFile;
        this.mode = mode;
    }

    /** Loads or builds the index. Safe to call from a background thread. */
    public void build() {
        try {
            List<Chunk> chunks = Chunking.SECTION.split(RunbookLibrary.load());
            KeywordIndex keyword = new KeywordIndex(chunks);
            if (mode == Mode.KEYWORD) {
                searcher = keyword;
            } else {
                VectorIndex vectors = loadOrBuild(chunks);
                searcher = mode == Mode.EMBEDDING ? vectors : new HybridSearch(keyword, vectors);
            }
            state.set(State.READY);
        } catch (RuntimeException e) {
            detail = e.getClass().getSimpleName() + ": " + e.getMessage();
            state.set(State.FAILED);
            LOG.log(System.Logger.Level.WARNING, "runbook index failed: {0}", detail);
        }
    }

    private VectorIndex loadOrBuild(List<Chunk> chunks) {
        if (indexFile != null && Files.exists(indexFile)) {
            try {
                VectorIndex loaded = VectorIndex.load(indexFile, embedder, chunks);
                detail = "loaded " + loaded.size() + " chunks from " + indexFile;
                LOG.log(System.Logger.Level.INFO, "runbook index {0}", detail);
                return loaded;
            } catch (IndexMismatchException e) {
                LOG.log(System.Logger.Level.INFO, "runbook index rebuilt: {0}", e.getMessage());
            }
        }
        long start = System.nanoTime();
        VectorIndex built = VectorIndex.build(chunks, Chunking.SECTION, embedder);
        detail = "embedded " + built.size() + " chunks with " + built.manifest().space().describe() + " in "
                + (System.nanoTime() - start) / 1_000_000 + " ms";
        LOG.log(System.Logger.Level.INFO, "runbook index {0}", detail);
        if (indexFile != null) {
            try {
                Files.createDirectories(indexFile.toAbsolutePath().getParent());
                built.save(indexFile);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return built;
    }

    public State state() {
        return state.get();
    }

    public String detail() {
        return detail;
    }

    /** Empty while the index is building or if it failed. */
    public Optional<List<Hit>> search(String query, int k) {
        Searcher s = searcher;
        return state.get() == State.READY && s != null ? Optional.of(s.searchRunbooks(query, k)) : Optional.empty();
    }
}
