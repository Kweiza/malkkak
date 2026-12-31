package app.malgyeol.npuprobe;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;

/** 일반 앱의 권한으로 NPU 를 쓸 수 있는지, APK 에 넣은 작은 그래프로 보여 주는 화면. */
public final class ProbeActivity extends Activity {
    private TextView screen;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        screen = new TextView(this);
        screen.setPadding(48, 160, 48, 48);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(screen);
        setContentView(scroll);
        if (state == null) new Thread(this::probe).start();
    }

    private void probe() {
        try {
            new Probe(this, this::show).run(bundled());
        } catch (IOException error) {
            show(error.toString());
        }
    }

    private void show(String line) {
        runOnUiThread(() -> screen.append(line + "\n"));
    }

    /** APK 에 넣은 작은 그래프를 풀고, 그것을 돌리는 인자를 만든다. */
    private List<String> bundled() throws IOException {
        File item = new File(getFilesDir(), "probe");
        item.mkdirs();
        for (String name : getAssets().list("probe")) {
            try (InputStream in = getAssets().open("probe/" + name);
                    OutputStream out = new FileOutputStream(new File(item, name))) {
                in.transferTo(out);
            }
        }
        return Arrays.asList(
                "--input", getFilesDir().getPath(),
                "--output", getFilesDir() + "/out",
                "--items", "probe",
                "--repeat", "3",
                item + "/probe_ctx.onnx");
    }
}
