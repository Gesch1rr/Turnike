package com.bilet.support;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;

public final class FaultTrigger {

    private static final Pattern TABLE_NAME = Pattern.compile("^[a-z_][a-z0-9_]*$");
    private static final AtomicInteger SEQ = new AtomicInteger();

    private final JdbcTemplate jdbc;
    private final List<InstalledTrigger> installed = new CopyOnWriteArrayList<>();

    private record InstalledTrigger(String table, String triggerName, String functionName, String sequenceName) {}

    public FaultTrigger(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void always(String table, String timingAndEvent) {
        install(table, timingAndEvent, null, false);
    }

    public void always(String table, String timingAndEvent, String whenCondition) {
        install(table, timingAndEvent, whenCondition, false);
    }

    public void once(String table, String timingAndEvent) {
        install(table, timingAndEvent, null, true);
    }

    public void once(String table, String timingAndEvent, String whenCondition) {
        install(table, timingAndEvent, whenCondition, true);
    }

    public void clear() {
        for (InstalledTrigger t : installed) {
            jdbc.execute("DROP TRIGGER IF EXISTS " + t.triggerName() + " ON " + t.table());
            jdbc.execute("DROP FUNCTION IF EXISTS " + t.functionName() + "()");
            if (t.sequenceName() != null) {
                jdbc.execute("DROP SEQUENCE IF EXISTS " + t.sequenceName());
            }
        }
        installed.clear();
    }

    private void install(String table, String timingAndEvent, String whenCondition, boolean once) {
        if (table == null || !TABLE_NAME.matcher(table).matches()) {
            throw new IllegalArgumentException("Invalid table name: " + table);
        }
        int id = SEQ.incrementAndGet();
        String triggerName = "fault_trg_" + id;
        String functionName = "fault_fn_" + id;
        String sequenceName = once ? "fault_seq_" + id : null;
        if (once) {
            jdbc.execute("CREATE SEQUENCE " + sequenceName);
            jdbc.execute("CREATE FUNCTION " + functionName + "() RETURNS trigger AS $$ "
                    + "BEGIN "
                    + "IF nextval('" + sequenceName + "') = 1 THEN "
                    + "RAISE EXCEPTION 'injected fault'; "
                    + "END IF; "
                    + "RETURN NEW; "
                    + "END; "
                    + "$$ LANGUAGE plpgsql");
        } else {
            jdbc.execute("CREATE FUNCTION " + functionName + "() RETURNS trigger AS $$ "
                    + "BEGIN "
                    + "RAISE EXCEPTION 'injected fault'; "
                    + "END; "
                    + "$$ LANGUAGE plpgsql");
        }
        String whenClause = (whenCondition == null || whenCondition.isBlank())
                ? ""
                : " WHEN (" + whenCondition + ")";
        jdbc.execute("CREATE TRIGGER " + triggerName + " " + timingAndEvent + " ON " + table
                + " FOR EACH ROW" + whenClause + " EXECUTE FUNCTION " + functionName + "()");
        installed.add(new InstalledTrigger(table, triggerName, functionName, sequenceName));
    }
}
