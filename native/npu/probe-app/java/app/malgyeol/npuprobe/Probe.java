package app.malgyeol.npuprobe;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/** 네이티브 쪽에 그래프를 돌리게 하고, 사건마다 나오는 한 줄을 files/result.jsonl 과 받는 쪽에 보낸다. */
final class Probe {
    static {
        System.loadLibrary("npuprobe");
    }

    private final Context context;
    private final Consumer<String> listener;
    private OutputStream result;

    Probe(Context context, Consumer<String> listener) {
        this.context = context;
        this.listener = listener;
    }

    private native int run(String[] arguments);

    /** cli/chain.hpp 의 인자. --lib 은 앱의 라이브러리 폴더로 채운다. */
    void run(List<String> given) throws IOException {
        List<String> arguments = new ArrayList<>(Arrays.asList("--lib", context.getApplicationInfo().nativeLibraryDir));
        arguments.addAll(given);
        result = new FileOutputStream(new File(context.getFilesDir(), "result.jsonl"));
        say("끝: 종료 코드 " + run(arguments.toArray(new String[0])));
        result.close();
    }

    /** 네이티브 쪽이 사건마다 부른다. */
    private void say(String line) {
        try {
            result.write((line + "\n").getBytes("UTF-8"));
        } catch (IOException error) {
            line += " (" + error + ")";
        }
        listener.accept(line);
    }
}
