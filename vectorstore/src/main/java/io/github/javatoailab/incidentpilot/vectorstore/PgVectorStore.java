package io.github.javatoailab.incidentpilot.vectorstore;

import io.github.javatoailab.incidentpilot.runbooks.EmbeddingSpace;
import io.github.javatoailab.incidentpilot.runbooks.IndexMismatchException;
import org.postgresql.PGConnection;
import org.postgresql.util.PGobject;

import java.io.IOException;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Embeddings in a PostgreSQL table, searched with pgvector.
 *
 * <p>Everything a Java team already knows about PostgreSQL still applies: the vectors sit in an
 * ordinary table next to their metadata, the approximate index is created with {@code CREATE INDEX},
 * a filter is a {@code WHERE} clause, and the planner decides how to combine them. That last part is
 * the one to watch. With an HNSW index the filter is applied to what the index returns, so a selective
 * filter can leave fewer than {@code k} rows unless iterative scans are on (pgvector 0.8 and later).
 *
 * <p>The embedding space is recorded in a {@code vector_spaces} table and checked on open, the same
 * rule as Article 11's index manifest: a table of vectors is only valid for the model that made them.
 */
public final class PgVectorStore implements VectorStore {

    /** The approximate index on the embedding column. */
    public sealed interface Index permits Hnsw, IvfFlat, NoIndex {
    }

    /** A navigable graph. {@code m}: links per node. {@code efConstruction}: candidates considered while building. */
    public record Hnsw(int m, int efConstruction) implements Index {
        public static Hnsw defaults() {
            return new Hnsw(16, 64);
        }
    }

    /** Vectors bucketed around {@code lists} centroids; a query looks in the nearest {@code probes} buckets. */
    public record IvfFlat(int lists) implements Index {
    }

    /** No vector index: every query is an exact scan, like Article 11. */
    public record NoIndex() implements Index {
    }

    /** How a query uses the index. pgvector's defaults are {@code ef_search=40}, {@code probes=1}, iterative scan off. */
    public record Search(int efSearch, int probes, IterativeScan iterativeScan) {
        public static Search defaults() {
            return new Search(40, 1, IterativeScan.OFF);
        }

        public Search withEfSearch(int ef) {
            return new Search(ef, probes, iterativeScan);
        }

        public Search withIterativeScan(IterativeScan mode) {
            return new Search(efSearch, probes, mode);
        }
    }

    /**
     * pgvector 0.8: when the filter throws away too many of the index's candidates, keep walking the
     * index instead of returning short. {@code RELAXED_ORDER} may return rows slightly out of order,
     * which {@link #nearest} fixes by re-sorting.
     */
    public enum IterativeScan {
        OFF("off"), RELAXED_ORDER("relaxed_order"), STRICT_ORDER("strict_order");

        final String setting;

        IterativeScan(String setting) {
            this.setting = setting;
        }
    }

    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]{0,40}");
    private static final Pattern SERVICE = Pattern.compile("[A-Za-z0-9._-]+");

    private final Connection connection;
    private final String table;
    private final EmbeddingSpace space;
    private final Index index;
    private Search search = Search.defaults();
    private boolean customPlans = true;
    private boolean bindAsText;
    private long lastBuildMillis;

    private PgVectorStore(Connection connection, String table, EmbeddingSpace space, Index index) {
        this.connection = connection;
        this.table = table;
        this.space = space;
        this.index = index;
    }

    /**
     * Connects and makes sure the table exists for {@code space}.
     *
     * @param recreate drop and recreate the table (and its recorded space) first
     * @throws IndexMismatchException if the table already holds vectors from another embedding space
     */
    public static PgVectorStore open(String jdbcUrl, String table, EmbeddingSpace space, Index index, boolean recreate) {
        if (!IDENTIFIER.matcher(table).matches()) {
            throw new IllegalArgumentException("not a plain table name: " + table);
        }
        try {
            Connection connection = DriverManager.getConnection(jdbcUrl);
            PgVectorStore store = new PgVectorStore(connection, table, space, Objects.requireNonNull(index));
            store.prepare(recreate);
            return store;
        } catch (SQLException e) {
            throw new IllegalStateException("can't open " + table + ": " + e.getMessage(), e);
        }
    }

    private void prepare(boolean recreate) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("CREATE EXTENSION IF NOT EXISTS vector");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS vector_spaces (
                        table_name      text PRIMARY KEY,
                        model           text NOT NULL,
                        dimensions      int  NOT NULL,
                        document_prefix text NOT NULL,
                        query_prefix    text NOT NULL)""");
            if (recreate) {
                st.execute("DROP TABLE IF EXISTS " + table);
                st.execute("DELETE FROM vector_spaces WHERE table_name = '" + table + "'");
            }
        }
        EmbeddingSpace recorded = recordedSpace();
        if (recorded == null) {
            try (PreparedStatement ps = connection.prepareStatement("INSERT INTO vector_spaces VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, table);
                ps.setString(2, space.model());
                ps.setInt(3, space.dimensions());
                ps.setString(4, space.documentPrefix());
                ps.setString(5, space.queryPrefix());
                ps.executeUpdate();
            }
        } else if (!recorded.equals(space)) {
            throw new IndexMismatchException("table " + table + " holds vectors from " + recorded.describe()
                    + " but the embedder is " + space.describe() + "; re-embed into a new table instead of mixing them");
        }
        try (Statement st = connection.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS " + table + " ("
                    + "id text PRIMARY KEY, services text[] NOT NULL, embedding vector(" + space.dimensions() + ") NOT NULL)");
            st.execute("CREATE INDEX IF NOT EXISTS " + table + "_services_idx ON " + table + " USING gin (services)");
        }
    }

    private EmbeddingSpace recordedSpace() throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT model, dimensions, document_prefix, query_prefix FROM vector_spaces WHERE table_name = ?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new EmbeddingSpace(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4)) : null;
            }
        }
    }

    public void setSearch(Search search) {
        this.search = Objects.requireNonNull(search);
    }

    public Search search() {
        return search;
    }

    /**
     * Whether every search is planned with its actual values ({@code plan_cache_mode = force_custom_plan},
     * the default here) or PostgreSQL may switch to a generic plan ({@code auto}, PostgreSQL's default).
     *
     * <p>This matters from Java in a way it doesn't from psql. After five executions of the same
     * {@code PreparedStatement}, pgjdbc switches to a server-side prepared statement, and PostgreSQL may
     * then reuse one generic plan for every parameter value. A generic plan can't know how common the
     * filtered service is, guesses 0.5% of rows, and picks "find every matching row, then sort by
     * distance". For a common service that is a sort over tens of thousands of vectors on every query.
     */
    public void setCustomPlans(boolean customPlans) {
        this.customPlans = customPlans;
    }

    /**
     * How the query vector is sent. By default it is bound as pgvector's own {@code vector} type. With
     * {@code true} it is bound as a string and cast in the SQL ({@code ?::vector}), the way most first
     * attempts are written. Under a custom plan the two are the same; under a generic plan the cast is
     * evaluated again for every row the plan scores, which turned a 139 ms query into a 2.3 s one.
     */
    public void setBindAsText(boolean bindAsText) {
        this.bindAsText = bindAsText;
    }

    @Override
    public String name() {
        String idx = switch (index) {
            case Hnsw h -> "HNSW m=%d ef_construction=%d; ef_search=%d".formatted(h.m(), h.efConstruction(), search.efSearch());
            case IvfFlat f -> "IVFFlat lists=%d; probes=%d".formatted(f.lists(), search.probes());
            case NoIndex n -> "no vector index (exact scan)";
        };
        return "pgvector " + extensionVersion() + ", " + idx + ", iterative scan " + search.iterativeScan().setting
                + (customPlans ? "" : ", plan cache auto") + (bindAsText ? ", vector bound as text" : "");
    }

    /** Bulk-loads with {@code COPY}, the fastest way into PostgreSQL. */
    @Override
    public void add(List<StoredVector> rows) {
        StringBuilder data = new StringBuilder(rows.size() * space.dimensions() * 12);
        for (StoredVector row : rows) {
            if (row.vector().length != space.dimensions()) {
                throw new IllegalArgumentException(row.id() + " has " + row.vector().length + " dimensions, table has " + space.dimensions());
            }
            data.append(copyEscape(row.id())).append('\t')
                    .append('{').append(String.join(",", row.services().stream().map(PgVectorStore::arrayElement).toList())).append('}')
                    .append('\t').append(Vectors.toPgVector(row.vector())).append('\n');
        }
        try {
            connection.unwrap(PGConnection.class).getCopyAPI()
                    .copyIn("COPY " + table + " (id, services, embedding) FROM STDIN", new StringReader(data.toString()));
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("COPY into " + table + " failed: " + e.getMessage(), e);
        }
    }

    /** Creates the vector index over the loaded rows and refreshes the planner's statistics. */
    @Override
    public void finishLoading() {
        String ddl = switch (index) {
            case Hnsw h -> "CREATE INDEX " + table + "_embedding_idx ON " + table
                    + " USING hnsw (embedding vector_cosine_ops) WITH (m = " + h.m() + ", ef_construction = " + h.efConstruction() + ")";
            case IvfFlat f -> "CREATE INDEX " + table + "_embedding_idx ON " + table
                    + " USING ivfflat (embedding vector_cosine_ops) WITH (lists = " + f.lists() + ")";
            case NoIndex n -> null;
        };
        long start = System.nanoTime();
        try (Statement st = connection.createStatement()) {
            st.execute("SET maintenance_work_mem = '1GB'");
            if (ddl != null) {
                st.execute("DROP INDEX IF EXISTS " + table + "_embedding_idx");
                st.execute(ddl);
            }
            st.execute("ANALYZE " + table);
        } catch (SQLException e) {
            throw new IllegalStateException("building the index on " + table + " failed: " + e.getMessage(), e);
        }
        lastBuildMillis = (System.nanoTime() - start) / 1_000_000;
    }

    @Override
    public List<Neighbor> nearest(float[] query, int k, String service) {
        String vector = Vectors.toPgVector(query);
        List<Neighbor> result = new ArrayList<>(k);
        try {
            connection.setAutoCommit(false);
            try (Statement st = connection.createStatement()) {
                st.execute("SET LOCAL plan_cache_mode = " + (customPlans ? "force_custom_plan" : "auto"));
                st.execute("SET LOCAL hnsw.ef_search = " + search.efSearch());
                st.execute("SET LOCAL ivfflat.probes = " + search.probes());
                st.execute("SET LOCAL hnsw.iterative_scan = " + search.iterativeScan().setting);
                st.execute("SET LOCAL ivfflat.iterative_scan = "
                        + (search.iterativeScan() == IterativeScan.OFF ? "off" : "relaxed_order"));
            }
            try (PreparedStatement ps = connection.prepareStatement(querySql(service != null))) {
                bind(ps, vector, k, service);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        result.add(new Neighbor(rs.getString(1), 1 - rs.getDouble(2)));
                    }
                }
            }
            connection.commit();
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IllegalStateException("search on " + table + " failed: " + e.getMessage(), e);
        }
        // relaxed_order can hand rows back slightly out of order
        result.sort(Comparator.comparingDouble(Neighbor::score).reversed());
        return result;
    }

    /** The plan PostgreSQL picks for a search, e.g. the HNSW index, or the GIN index plus a sort. */
    public String explain(float[] query, int k, String service) {
        return explain(query, k, service, false);
    }

    /**
     * As {@link #explain(float[], int, String)}. With {@code generic}, the plan a reused prepared
     * statement can end up with: the statement is prepared with typed parameters and explained under
     * {@code force_generic_plan}, so the planner can't see the values.
     */
    public String explain(float[] query, int k, String service, boolean generic) {
        StringBuilder plan = new StringBuilder();
        String vector = Vectors.toPgVector(query);
        try {
            connection.setAutoCommit(false);
            try (Statement st = connection.createStatement()) {
                st.execute("SET LOCAL plan_cache_mode = " + (generic ? "force_generic_plan" : "force_custom_plan"));
                st.execute("SET LOCAL hnsw.ef_search = " + search.efSearch());
                st.execute("SET LOCAL hnsw.iterative_scan = " + search.iterativeScan().setting);
                String sql;
                if (generic) {
                    String vectorType = bindAsText ? "varchar" : "vector";
                    st.execute("PREPARE explain_me(" + vectorType + (service != null ? ", text" : "") + ", " + vectorType + ", int) AS "
                            + numbered(querySql(service != null)));
                    sql = "EXPLAIN (COSTS OFF) EXECUTE explain_me('" + vector + "'" + (service != null ? ", '" + service + "'" : "")
                            + ", '" + vector + "', " + k + ")";
                } else {
                    sql = null;
                }
                if (sql != null) {
                    try (ResultSet rs = st.executeQuery(sql)) {
                        while (rs.next()) {
                            plan.append(rs.getString(1)).append('\n');
                        }
                    }
                    st.execute("DEALLOCATE explain_me");
                }
            }
            if (!generic) {
                try (PreparedStatement ps = connection.prepareStatement("EXPLAIN (COSTS OFF) " + querySql(service != null))) {
                    bind(ps, vector, k, service);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            plan.append(rs.getString(1)).append('\n');
                        }
                    }
                }
            }
            connection.commit();
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IllegalStateException("explain failed: " + e.getMessage(), e);
        }
        return plan.toString();
    }

    private String querySql(boolean filtered) {
        String param = bindAsText ? "?::vector" : "?";
        return "SELECT id, embedding <=> " + param + " AS distance FROM " + table
                + (filtered ? " WHERE services @> ARRAY[?]::text[]" : "")
                + " ORDER BY embedding <=> " + param + " LIMIT ?";
    }

    /** {@code ? ... ?} to {@code $1 ... $n}, for a server-side {@code PREPARE}. */
    private static String numbered(String sql) {
        StringBuilder out = new StringBuilder();
        int n = 0;
        for (char c : sql.toCharArray()) {
            if (c == '?') {
                out.append('$').append(++n);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private void bind(PreparedStatement ps, String vector, int k, String service) throws SQLException {
        Object value = vector;
        if (!bindAsText) {
            PGobject typed = new PGobject();
            typed.setType("vector");
            typed.setValue(vector);
            value = typed;
        }
        int i = 1;
        ps.setObject(i++, value);
        if (service != null) {
            ps.setString(i++, service);
        }
        ps.setObject(i++, value);
        ps.setInt(i, k);
    }

    public long lastBuildMillis() {
        return lastBuildMillis;
    }

    /**
     * Reads the table and its vector index into PostgreSQL's buffer cache, so the first measured queries
     * don't pay for disk reads the later ones skip. Needs {@code shared_buffers} larger than both.
     */
    public void prewarm() {
        try (Statement st = connection.createStatement()) {
            connection.setAutoCommit(true);
            st.execute("CREATE EXTENSION IF NOT EXISTS pg_prewarm");
            st.execute("SELECT pg_prewarm('" + table + "'), pg_prewarm(to_regclass('" + table + "_embedding_idx'))");
            st.execute("SELECT pg_prewarm(reltoastrelid) FROM pg_class WHERE relname = '" + table + "' AND reltoastrelid <> 0");
        } catch (SQLException e) {
            throw new IllegalStateException("pg_prewarm failed: " + e.getMessage(), e);
        }
    }

    /** Bytes on disk: the table (with its TOAST data) and the vector index. */
    public long[] sizes() {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT pg_table_size('" + table + "'), "
                     + "coalesce(pg_relation_size(to_regclass('" + table + "_embedding_idx')), 0)")) {
            rs.next();
            return new long[] {rs.getLong(1), rs.getLong(2)};
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public String extensionVersion() {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT extversion FROM pg_extension WHERE extname = 'vector'")) {
            return rs.next() ? rs.getString(1) : "?";
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs one statement and returns PostgreSQL's error message, or {@code null} if it succeeded. */
    public String tryStatement(String sql) {
        try (Statement st = connection.createStatement()) {
            connection.setAutoCommit(true);
            st.execute(sql);
            return null;
        } catch (SQLException e) {
            return e.getMessage();
        }
    }

    private void rollbackQuietly() {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // the original error is the one worth reporting
        }
    }

    private static String copyEscape(String value) {
        return value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n");
    }

    private static String arrayElement(String service) {
        if (!SERVICE.matcher(service).matches()) {
            throw new IllegalArgumentException("service names are letters, digits, '.', '_' and '-': " + service);
        }
        return service;
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // nothing useful to do
        }
    }
}
