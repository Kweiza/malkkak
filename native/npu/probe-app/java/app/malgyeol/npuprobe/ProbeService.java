package app.malgyeol.npuprobe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/**
 * 실제 encoder 를 재는 자리. scripts/npu/measure.sh 가 adb 셸에서 인자를 주어 켠다. 화면이 꺼지면 시스템이 앱을 얼리므로
 * (삼성 Freecess) 실제 앱의 전사와 같이 전면 서비스로 돌린다. 다 돌면 프로세스를 끝내 재는 쪽에 알린다.
 */
public final class ProbeService extends Service {
    private static final String CHANNEL = "probe";

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        getSystemService(NotificationManager.class)
                .createNotificationChannel(new NotificationChannel(CHANNEL, "NPU 시험", NotificationManager.IMPORTANCE_LOW));
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("NPU 시험 중")
                .build();
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        List<String> arguments = Arrays.asList(intent.getStringExtra("arguments").split(" "));
        new Thread(() -> measure(arguments)).start();
        return START_NOT_STICKY;
    }

    private void measure(List<String> arguments) {
        try {
            new Probe(this, line -> {}).run(arguments);
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        System.exit(0);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
