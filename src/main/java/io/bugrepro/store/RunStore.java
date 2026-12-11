package io.bugrepro.store;

import io.bugrepro.core.FailureReason;
import io.bugrepro.core.RunResult;
import io.bugrepro.util.Json;
import io.bugrepro.util.Text;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Run history and progress events in SQLite (one file in the data volume). */
public final class RunStore {

    private final String url;

    public RunStore(Path dbFile) {
        try {
            Files.createDirectories(dbFile.getParent());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        this.url = "jdbc:sqlite:" + dbFile;
        try (Connection c = conn(); Statement s = c.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            s.execute("""
                    create table if not exists runs(
                      id text primary key, created_at integer, repo text, issue text, title text, model text,
                      mode text, status text, verdict text, set_name text, bug_id text, result_json text)""");
            s.execute("create table if not exists events(run_id text, seq integer, json text)");
            s.execute("create index if not exists events_run on events(run_id, seq)");
            s.execute("create index if not exists runs_created on runs(created_at)");
            for (String col : List.of("failure", "reason")) {
                try {
                    s.execute("alter table runs add column " + col + " text");
                } catch (Exception alreadyThere) {
                    // column exists
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("could not open database: " + e.getMessage(), e);
        }
    }

    private Connection conn() throws Exception {
        Connection c = DriverManager.getConnection(url);
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA busy_timeout=5000");
        }
        return c;
    }

    public synchronized void save(RunResult r) {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("""
                insert into runs(id, created_at, repo, issue, title, model, mode, status, verdict, set_name, bug_id, result_json,
                  failure, reason)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                on conflict(id) do update set title=excluded.title, model=excluded.model, status=excluded.status,
                  verdict=excluded.verdict, result_json=excluded.result_json, failure=excluded.failure, reason=excluded.reason""")) {
            r.failure = FailureReason.of(r);
            ps.setString(1, r.runId);
            ps.setLong(2, r.createdAt == 0 ? System.currentTimeMillis() : r.createdAt);
            ps.setString(3, r.repo);
            ps.setString(4, r.issueUrl);
            ps.setString(5, r.issueTitle);
            ps.setString(6, r.model);
            ps.setString(7, r.mode);
            ps.setString(8, r.status);
            ps.setString(9, r.verdict);
            ps.setString(10, r.setName);
            ps.setString(11, r.bugId);
            ps.setString(12, Json.write(r));
            ps.setString(13, r.failure);
            ps.setString(14, Text.truncate(r.reason == null ? "" : r.reason, 500));
            ps.executeUpdate();
        } catch (Exception e) {
            throw new IllegalStateException("could not save run: " + e.getMessage(), e);
        }
    }

    public RunResult get(String id) {
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement("select result_json, status, verdict, reason from runs where id=?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                RunResult r = Json.read(rs.getString(1), RunResult.class);
                r.status = rs.getString(2);
                r.verdict = rs.getString(3);
                if (rs.getString(4) != null && !rs.getString(4).isBlank() && (r.reason == null || r.reason.isBlank())) {
                    r.reason = rs.getString(4);
                }
                r.failure = FailureReason.of(r);
                return r;
            }
        } catch (Exception e) {
            return null;
        }
    }

    public List<Map<String, Object>> list(int limit, boolean includeBenchmarks) {
        List<Map<String, Object>> out = new ArrayList<>();
        String sql = "select id, created_at, repo, issue, title, model, mode, status, verdict, set_name, bug_id, failure, reason from runs "
                + (includeBenchmarks ? "" : "where set_name is null ") + "order by created_at desc limit ?";
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString(1));
                    m.put("createdAt", rs.getLong(2));
                    m.put("repo", rs.getString(3));
                    m.put("issue", rs.getString(4));
                    m.put("title", rs.getString(5));
                    m.put("model", rs.getString(6));
                    m.put("mode", rs.getString(7));
                    m.put("status", rs.getString(8));
                    m.put("verdict", rs.getString(9));
                    m.put("set", rs.getString(10));
                    m.put("bugId", rs.getString(11));
                    m.put("failure", rs.getString(12));
                    m.put("reason", rs.getString(13));
                    out.add(m);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    public synchronized int appendEvent(String runId, String json) {
        try (Connection c = conn()) {
            int seq;
            try (PreparedStatement ps = c.prepareStatement("select coalesce(max(seq), 0) + 1 from events where run_id=?")) {
                ps.setString(1, runId);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    seq = rs.getInt(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement("insert into events(run_id, seq, json) values(?,?,?)")) {
                ps.setString(1, runId);
                ps.setInt(2, seq);
                ps.setString(3, json);
                ps.executeUpdate();
            }
            return seq;
        } catch (Exception e) {
            return -1;
        }
    }

    public List<String> events(String runId) {
        List<String> out = new ArrayList<>();
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("select json from events where run_id=? order by seq")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getString(1));
            }
        } catch (Exception e) {
            // empty
        }
        return out;
    }

    /** Runs left RUNNING by a crash/restart are marked failed at startup. */
    public void failInterrupted() {
        try (Connection c = conn(); Statement s = c.createStatement()) {
            s.executeUpdate("""
                    update runs set status='FAILED', verdict='ERROR', failure='Interrupted',
                      reason='Interrupted: the app restarted while this run was in progress.'
                    where status in ('RUNNING','QUEUED')""");
        } catch (Exception ignored) {
            // nothing to do
        }
    }

    /** Fills the failure/reason columns for runs saved before those columns existed. */
    public void backfillFailures() {
        List<String> ids = new ArrayList<>();
        try (Connection c = conn(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("select id from runs where failure is null and verdict is not null and verdict <> 'REPRODUCED'")) {
            while (rs.next()) ids.add(rs.getString(1));
        } catch (Exception e) {
            return;
        }
        for (String id : ids) {
            RunResult r = get(id);
            if (r == null) continue;
            try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("update runs set failure=?, reason=? where id=?")) {
                ps.setString(1, r.failure);
                ps.setString(2, Text.truncate(r.reason == null ? "" : r.reason, 500));
                ps.setString(3, id);
                ps.executeUpdate();
            } catch (Exception ignored) {
                // leave it unlabeled
            }
        }
    }

    /** Deletes one finished, non-benchmark run and its events. Returns false if there is no such run. */
    public synchronized boolean delete(String id) {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "delete from runs where id=? and set_name is null and status not in ('QUEUED','RUNNING')")) {
            ps.setString(1, id);
            if (ps.executeUpdate() == 0) return false;
            deleteEvents(c, "delete from events where run_id=?", id);
            return true;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Deletes every finished run in the history (benchmark runs are kept: the Results page links to them). */
    public synchronized int deleteFinished() {
        try (Connection c = conn(); Statement s = c.createStatement()) {
            int n = s.executeUpdate("delete from runs where set_name is null and status not in ('QUEUED','RUNNING')");
            s.executeUpdate("delete from events where run_id not in (select id from runs)");
            return n;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void deleteEvents(Connection c, String sql, String id) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.executeUpdate();
        }
    }
}
