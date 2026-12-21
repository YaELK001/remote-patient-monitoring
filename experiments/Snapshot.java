import java.sql.DriverManager;
import java.util.UUID;

/** Independent reference for the browser measurements. */
class Snapshot {
    public static void main(String[] args) throws Exception {
        try (var db = DriverManager.getConnection(System.getenv("RPM_DB_URL"),
                System.getenv("RPM_DB_USER"), System.getenv("RPM_DB_PASSWORD"))) {
            db.setReadOnly(true);
            try (var query = db.prepareStatement("""
                    SELECT json_build_object('runId',run_id, 'seq',seq, 'tick',tick,
                        'patientNo',patient_no, 'generatedAt',floor(extract(epoch from generated_at)*1000)::bigint,
                        'heartRateBpm',heart_rate_bpm,'spo2Pct',spo2_pct,'temperatureC',temperature_c)
                    FROM reading WHERE run_id=? ORDER BY seq
                    """)) {
                query.setObject(1, UUID.fromString(args[0]));
                try (var rows = query.executeQuery()) {
                    while (rows.next()) System.out.println(rows.getString(1));
                }
            }
        }
    }
}
