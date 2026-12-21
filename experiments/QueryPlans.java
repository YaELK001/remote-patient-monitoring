import java.sql.DriverManager;
import java.util.UUID;

/** Inspect existing lab data without providing any SQL write path. */
class QueryPlans {
    public static void main(String[] args) throws Exception {
        try (var db = DriverManager.getConnection(System.getenv("RPM_DB_URL"),
                System.getenv("RPM_DB_USER"), System.getenv("RPM_DB_PASSWORD"))) {
            db.setReadOnly(true);
            try (var lookup = db.createStatement();
                 var result = lookup.executeQuery("""
                         SELECT run_id,last_seq FROM simulation_run WHERE state = 'COMPLETED'
                         ORDER BY last_seq DESC LIMIT 1
                         """)) {
                if (!result.next()) throw new IllegalStateException("Complete a lab run first");
                UUID id = result.getObject(1,UUID.class);
                int count = result.getInt(2);
                System.out.println("Plan inspection for " + count + " stored readings");
                for (String query : new String[]{
                        "SELECT * FROM reading WHERE run_id=? AND seq>1200 AND seq<=1350 ORDER BY seq LIMIT 100",
                        "SELECT * FROM reading WHERE run_id=? AND patient_no=3 ORDER BY tick DESC LIMIT 120"}) {
                    try (var explain = db.prepareStatement("EXPLAIN (ANALYZE, BUFFERS) " + query)) {
                        explain.setObject(1,id);
                        try (var rows = explain.executeQuery()) {
                            while (rows.next()) System.out.println(rows.getString(1));
                        }
                    }
                }
            }
        }
    }
}
