package app.malgyeol.driver;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.Process;
import android.system.Os;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * 화면을 켜지 않고 릴리스 앱에 일을 시킨다. scripts/android/measure_app.py 가 am instrument 로 부른다.
 *
 * 앱에 시험용 문을 내지 않으려고 따로 둔다. 같은 열쇠로 서명한 것만 앱 안에서 돌 수 있다. 설치와 처리는 앱의 화면이 부르는
 * 것과 같은 시스템 작업과 서비스로 시작하므로, 그 뒤는 모두 앱이 스스로 한다.
 *
 * 시킬 일은 부르는 쪽이 준 인자가 아니라 adb 셸이 쓴 파일에서 읽는다. 계측은 폰의 다른 앱도 부를 수 있지만 그 파일은 만들지 못한다.
 *
 * 이름이 {@link #MINE} 으로 시작하는 녹음만 만들고, 읽고, 지운다. 사용자의 녹음은 건드리지 않는다.
 */
public final class Driver extends Instrumentation {
    static final String MINE = "measure-";

    private static final String SHELL_FOLDER = "/data/local/tmp/malgyeol/";

    private final Properties request = new Properties();
    private String requestPath;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        requestPath = arguments.getString("request", "");
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            readRequest();
            result.putString("said", run(argument("do")));
            finish(Activity.RESULT_OK, result);
        } catch (Exception e) {
            result.putString("said", e.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void readRequest() throws Exception {
        File file = new File(requestPath).getCanonicalFile();
        if (!file.getPath().startsWith(SHELL_FOLDER)) throw new SecurityException("시킬 일을 적는 자리가 아니다");
        try (FileInputStream in = new FileInputStream(file)) {
            if (Os.fstat(in.getFD()).st_uid != Process.SHELL_UID) throw new SecurityException("adb 셸이 쓴 것이 아니다");
            request.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    private String run(String action) throws Exception {
        switch (action) {
            case "install": return install();
            case "models": return models();
            case "add": return add();
            case "start": return startProcessing();
            case "cancel": return database("cancel", mine());
            // 엔진에 넣는 소리가 이 컴퓨터에서 견줄 때 쓴 것과 같은지 확인할 값. 처리하는 동안만 있는 파일이다.
            case "speech": return sha256(new File(recording(), "speech16k.wav"));
            case "export": return export();
            case "remove": return remove();
            case "count": return database("count");
            case "break": return breakNpuModel();
            case "digest": return digest();
            case "npucheck": return npuCheck();
            default: throw new IllegalArgumentException(action);
        }
    }

    /** 앱의 「파일에서 설치」가 맡기는 것과 같은 작업을 맡긴다. 확인과 배치는 앱의 설치기가 한다. */
    private String install() {
        PersistableBundle extras = new PersistableBundle();
        extras.putString("model", argument("model"));
        extras.putString("uri", Uri.fromFile(new File(argument("file"))).toString());
        ComponentName service = new ComponentName(app(), "app.malgyeol.feature.settings.models.ModelInstallService");
        JobInfo.Builder job = new JobInfo.Builder(Integer.parseInt(argument("job")), service).setExtras(extras);
        JobScheduler scheduler = app().getSystemService(JobScheduler.class).forNamespace("models");
        // 앱의 ModelInstallJobs 와 같다. 빠른 작업의 몫이 없으면 보통 작업으로 맡긴다.
        int result = scheduler.schedule(job.setExpedited(true).build());
        if (result != JobScheduler.RESULT_SUCCESS) result = scheduler.schedule(job.setExpedited(false).build());
        if (result != JobScheduler.RESULT_SUCCESS) throw new IllegalStateException("시스템이 작업을 받지 않았다");
        return "맡겼다";
    }

    /** 설치된 모델과 받다 만 것의 파일 이름과 크기. */
    private String models() {
        StringBuilder out = new StringBuilder();
        list(new File(app().getFilesDir(), "models"), "", out);
        return out.toString();
    }

    /** 설치된 모델의 파일들을 적은 차례로 이은 것의 해시. */
    private String digest() throws Exception {
        File models = new File(app().getFilesDir(), "models");
        return sha256(Stream.of(argument("files").split(",")).map(name -> new File(models, name)).toArray(File[]::new));
    }

    /** NPU 로 하는 도중에 조각 하나를 없애, CPU 로 이어지는지 본다. 앱이 스스로 모델을 거두며, 다시 설치하면 이것만 채운다. */
    private String breakNpuModel() throws IOException {
        File[] versions = new File(app().getFilesDir(), "models/asr-npu-w8").listFiles(File::isDirectory);
        for (File version : versions == null ? new File[0] : versions) {
            File[] places = version.listFiles(File::isDirectory);
            for (File place : places == null ? new File[0] : places) {
                if (Files.deleteIfExists(new File(place, "part5_ctx_qnn.bin").toPath())) return "조각 하나를 없앴다";
            }
        }
        throw new IOException("설치된 NPU 모델이 없다");
    }

    /** 앱이 NPU 를 확인해 적어 둔 설정 파일과 적은 때. 처음 NPU 로 전사하기 전에는 없다. */
    private String npuCheck() throws IOException {
        File file = new File(app().getFilesDir(), "datastore/npu_check.preferences_pb");
        return file.exists() ? file.lastModified() + " " + Base64.getEncoder().encodeToString(Files.readAllBytes(file.toPath())) : "";
    }

    private static void list(File folder, String prefix, StringBuilder out) {
        File[] files = folder.listFiles();
        for (File file : files == null ? new File[0] : files) {
            String path = prefix + file.getName();
            if (file.isDirectory()) list(file, path + "/", out);
            else out.append(path).append(' ').append(file.length()).append('\n');
        }
    }

    /** 앱이 녹음을 끝맺은 것과 같은 자리에 파일을 두고 목록에 올린다. */
    private String add() throws Exception {
        File folder = recording();
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("폴더를 만들지 못했다");
        File partial = new File(folder, "copying");
        Files.copy(new File(argument("file")).toPath(), partial.toPath(), StandardCopyOption.REPLACE_EXISTING);
        File audio = new File(folder, "audio.wav");
        Files.move(partial.toPath(), audio.toPath(), StandardCopyOption.ATOMIC_MOVE);
        return database("add", mine(), argument("millis"), Long.toString(audio.length()));
    }

    /** 줄을 세우고 처리 서비스를 깨운다. 어디까지 갔는지는 지켜보는 프로세스가 파일로 남긴다. */
    private String startProcessing() throws Exception {
        String id = mine();
        String said = database("enqueue", id, argument("language"));
        app().startForegroundService(new Intent().setClassName(app(), "app.malgyeol.core.processing.ProcessingService"));
        child("watch", outside(".tsv").getPath(), id);
        return said;
    }

    private String export() throws Exception {
        // SQLite 가 만든 파일은 adb 셸이 읽지 못하는 권한이라, 앱 안에서 만들어 옮겨 적는다.
        File inside = new File(app().getCacheDir(), "measure-result.db");
        database("export", inside.getPath(), mine());
        try (InputStream in = new FileInputStream(inside); OutputStream out = new FileOutputStream(outside(".db"))) {
            in.transferTo(out);
        }
        Files.delete(inside.toPath());
        return "꺼냈다";
    }

    /** 앱이 녹음을 지우는 차례와 같다. 도중에 끊기면 앱이 다음에 뜰 때 마저 지운다. */
    private String remove() throws Exception {
        File deleted = new File(recording().getPath() + ".deleted");
        if (recording().exists() && !recording().renameTo(deleted)) throw new IOException("지우지 못했다");
        String said = database("remove", mine());
        File[] files = deleted.listFiles();
        for (File file : files == null ? new File[0] : files) Files.delete(file.toPath());
        Files.deleteIfExists(deleted.toPath());
        for (String suffix : List.of(".tsv", ".db")) Files.deleteIfExists(outside(suffix).toPath());
        return said;
    }

    /** [files] 를 차례로 이은 것의 해시. */
    private static String sha256(File... files) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[1 << 20];
        for (File file : files) {
            try (InputStream in = new FileInputStream(file)) {
                for (int count; (count = in.read(block)) > 0; ) digest.update(block, 0, count);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    // ---- 도우미 ----

    private Context app() {
        return getTargetContext();
    }

    private String argument(String name) {
        String value = request.getProperty(name);
        if (value == null) throw new IllegalArgumentException(name + " 이 없다");
        return value;
    }

    private String mine() {
        String id = argument("id");
        if (!id.matches(MINE + "[a-z0-9]+")) throw new IllegalArgumentException("내가 만든 녹음이 아니다: " + id);
        return id;
    }

    private File recording() {
        return new File(app().getFilesDir(), "recordings/" + mine());
    }

    /** 앱의 자리 가운데 adb 셸이 읽을 수 있는 곳. 녹음마다 따로 둔다. */
    private File outside(String suffix) {
        return new File(app().getExternalFilesDir(null), mine() + suffix);
    }

    private String database(String... command) throws Exception {
        java.lang.Process process = child(command);
        String said = new String(process.getInputStream().readAllBytes());
        if (!process.waitFor(5, TimeUnit.MINUTES) || process.exitValue() != 0) throw new IOException(said);
        return said.trim();
    }

    /**
     * DB 는 다른 프로세스에서 연다. 앱이 쓰는 SQLite 와 Android 의 SQLite 는 다른 라이브러리라, 한 프로세스에서 같은 파일을
     * 함께 열면 한쪽이 닫을 때 다른 쪽의 잠금까지 풀린다.
     */
    private java.lang.Process child(String... command) throws IOException {
        List<String> line = new ArrayList<>(List.of(
            "/system/bin/app_process", "/", "app.malgyeol.driver.Database", command[0],
            app().getDatabasePath("malgyeol.db").getPath()));
        line.addAll(List.of(command).subList(1, command.length));
        ProcessBuilder builder = new ProcessBuilder(line).redirectErrorStream(true);
        builder.environment().put("CLASSPATH", getContext().getPackageCodePath());
        return builder.start();
    }
}
