package app.malgyeol.driver;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.SystemClock;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 앱의 사용자 번호로 도는 다른 프로세스에서 앱의 DB 를 읽고 쓴다. {@link Driver} 가 띄운다. */
public final class Database {
    private static final int POLL_MILLIS = 200;
    /** 처리 결과가 담기는 표. 모두 run_id 로 처리 단계에 딸려 있다. */
    private static final List<String> RESULTS =
        List.of("transcript_pieces", "words", "word_changes", "run_words", "word_speakers", "speaker_activity", "speakers", "utterances");

    public static void main(String[] args) {
        int exit = 0;
        try {
            run(args);
        } catch (Exception e) {
            // 이 프로세스에는 앱이 없어, 던진 채 두면 시스템이 까닭을 logcat 에만 적는다.
            System.out.println(e);
            exit = 1;
        }
        System.exit(exit);
    }

    private static void run(String[] args) throws Exception {
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(args[1], null, SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            db.rawQuery("PRAGMA busy_timeout = 20000", null).moveToFirst();
            db.execSQL("PRAGMA foreign_keys = ON");
            switch (args[0]) {
                case "add": add(db, args[2], Long.parseLong(args[3]), Long.parseLong(args[4])); break;
                case "cancel": cancel(db, args[2]); break;
                case "remove": remove(db, args[2]); break;
                case "enqueue": enqueue(db, args[2], args[3]); break;
                case "watch": watch(db, new File(args[2]), args[3]); break;
                case "export": export(db, new File(args[2]), args[3]); break;
                case "count": count(db); break;
                default: throw new IllegalArgumentException(args[0]);
            }
        }
    }

    /** 앱이 스스로 끝맺은 48kHz 모노 녹음과 같은 행. */
    private static void add(SQLiteDatabase db, String id, long millis, long bytes) {
        db.execSQL("INSERT OR IGNORE INTO recordings (id, title, created_at, duration_ms, size_bytes, state, is_recovered, is_favorite,"
            + " sample_rate, channels) VALUES (?, ?, ?, ?, ?, 'SAVED', 0, 0, 48000, 1)",
            new Object[] {id, id, System.currentTimeMillis(), millis, bytes});
        System.out.println("목록에 올렸다");
    }

    /** ProcessingRepository.cancel 과 같다. 앱은 다음 조각을 저장할 때 알아채고 멈춘다. 저장한 자리는 남는다. */
    private static void cancel(SQLiteDatabase db, String id) {
        db.execSQL("UPDATE processing_runs SET state = 'CANCELLED', pause_reason = NULL, updated_at = ?"
            + " WHERE recording_id = ? AND state IN ('QUEUED', 'RUNNING', 'PAUSED')", new Object[] {System.currentTimeMillis(), id});
        System.out.println("멈추라고 했다");
    }

    private static void remove(SQLiteDatabase db, String id) {
        db.execSQL("DELETE FROM recordings WHERE id = ?", new Object[] {id});
        System.out.println("지웠다");
    }

    /** ProcessingRepository.enqueue 와 같은 행을 넣는다. 사용자가 등록한 자주 쓰는 단어는 쓰지 않는다. 이미 있으면 앱을 다시 열었을 때처럼 저장한 자리부터 잇게 한다. */
    private static void enqueue(SQLiteDatabase db, String id, String language) {
        if (!"1".equals(one(db, "SELECT COUNT(*) FROM recordings WHERE id = ? AND state = 'SAVED'", id))) {
            throw new IllegalStateException("앱의 목록에 아직 없다: " + id);
        }
        long now = System.currentTimeMillis();
        db.beginTransaction();
        if ("0".equals(one(db, "SELECT COUNT(*) FROM processing_runs WHERE recording_id = ?", id))) {
            String insert = "INSERT INTO processing_runs (recording_id, stage, state, language, style, uses_words, processed_samples,"
                + " total_samples, idle_starts, created_at, updated_at) VALUES (?, ?, 'QUEUED', ?, ?, 0, 0, 0, 0, ?, ?)";
            db.execSQL(insert, new Object[] {id, "TRANSCRIBE", language, "VERBATIM", now, now});
            db.execSQL(insert, new Object[] {id, "DIARIZE", null, null, now, now});
            System.out.println("새로 줄을 세웠다");
        } else {
            db.execSQL("UPDATE processing_runs SET state = 'QUEUED', pause_reason = NULL, error_code = NULL, error_detail = NULL"
                + " WHERE recording_id = ? AND state != 'DONE'", new Object[] {id});
            System.out.println("저장한 자리부터 잇는다");
        }
        db.setTransactionSuccessful();
        db.endTransaction();
    }

    /**
     * 달라질 때마다 한 줄: 앱이 그것을 적은 때(기기가 켜진 뒤의 초), 단계, 상태, 저장한 표본, 전체 표본, 쉬는 까닭이나 오류,
     * 엔진이 연 모델의 정밀도(열기 전에는 빈칸). 첫 줄은 줄을 세운 때다.
     */
    private static void watch(SQLiteDatabase db, File file, String id) throws Exception {
        String rows = "SELECT stage, state, processed_samples, total_samples, coalesce(pause_reason, error_code || ' ' || error_detail, ''),"
            + " coalesce(engine_precision, ''), updated_at FROM processing_runs WHERE recording_id = ? ORDER BY id";
        String[] before = new String[2];
        try (PrintWriter out = new PrintWriter(new FileWriter(file, true), true)) {
            if (file.length() == 0) {
                long queued = Long.parseLong(one(db, "SELECT MIN(created_at) FROM processing_runs WHERE recording_id = ?", id));
                out.println(uptime(queued) + "\tTRANSCRIBE\tQUEUED\t0\t0\t\t");
            }
            while (true) {
                boolean isOver = true;
                int count = 0;
                try (Cursor cursor = db.rawQuery(rows, new String[] {id})) {
                    for (; cursor.moveToNext(); count++) {
                        String[] cells = new String[6];
                        Arrays.setAll(cells, i -> cursor.getString(i).replaceAll("\\s+", " "));
                        String line = String.join("\t", cells);
                        if (!line.equals(before[count])) out.println(uptime(cursor.getLong(6)) + "\t" + line);
                        before[count] = line;
                        isOver &= cells[1].equals("DONE");
                    }
                }
                if (isOver) return;
                Thread.sleep(POLL_MILLIS);
            }
        }
    }

    private static double uptime(long wallMillis) {
        return (SystemClock.elapsedRealtime() - (System.currentTimeMillis() - wallMillis)) / 1000.0;
    }

    /**
     * 내가 만든 녹음의 결과만 새 파일에 담는다. 적어 둔 표에서 그 녹음의 행만 옮기므로, 사용자의 녹음과 앞으로 생길
     * 다른 표(용어 사전 따위)는 기기를 떠나지 않는다.
     */
    private static void export(SQLiteDatabase db, File file, String id) {
        SQLiteDatabase.deleteDatabase(file);
        SQLiteDatabase.openOrCreateDatabase(file, null).close(); // 붙이는 쪽은 파일을 새로 만들지 않는다
        db.execSQL("ATTACH DATABASE ? AS copy", new Object[] {file.getPath()});
        db.execSQL("CREATE TABLE copy.processing_runs AS SELECT * FROM main.processing_runs WHERE recording_id = ?", new Object[] {id});
        for (String table : results(db)) {
            db.execSQL("CREATE TABLE copy." + table + " AS SELECT * FROM main." + table
                + " WHERE run_id IN (SELECT id FROM copy.processing_runs)");
        }
        db.execSQL("DETACH DATABASE copy");
    }

    /** DB 의 판과, 사용자의 녹음과 딸린 행의 수만 센다. 덮어 깐 앞뒤로 견줄 때 쓰고, 제목과 글은 읽지 않는다. */
    private static void count(SQLiteDatabase db) {
        Map<String, String> tables = new LinkedHashMap<>();
        tables.put("recordings", "id NOT LIKE ?");
        tables.put("markers", "recording_id NOT LIKE ?");
        tables.put("processing_runs", "recording_id NOT LIKE ?");
        for (String table : results(db)) tables.put(table, "run_id IN (SELECT id FROM processing_runs WHERE recording_id NOT LIKE ?)");
        System.out.println("DB 판 " + db.getVersion());
        tables.forEach((table, where) ->
            System.out.println(table + " " + one(db, "SELECT COUNT(*) FROM " + table + " WHERE " + where, Driver.MINE + "%")));
    }

    /** 앞선 판의 DB 에는 아직 없는 표가 있다. 덮어 깔기 앞에도 읽을 수 있게 있는 것만 쓴다. */
    private static List<String> results(SQLiteDatabase db) {
        return RESULTS.stream().filter(it -> !"0".equals(one(db, "SELECT COUNT(*) FROM sqlite_master WHERE name = ?", it))).toList();
    }

    private static String one(SQLiteDatabase db, String sql, String argument) {
        try (Cursor cursor = db.rawQuery(sql, new String[] {argument})) {
            cursor.moveToFirst();
            return cursor.getString(0);
        }
    }
}
