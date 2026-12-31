package app.malgyeol.npuprobe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/**
 * scripts/npu/measure.sh 가 adb 셸에서 켠다. 실제 앱의 전사(ProcessingService)처럼 전면 서비스로 돌며 폰이 잠들지 않게 한다.
 * 화면이 꺼지면 시스템이 앱을 얼리고(삼성 Freecess) 폰도 잠들기 때문이다.
 *
 * 인자가 있으면 encoder 를 재고, 다 돌면 프로세스를 끝내 재는 쪽에 알린다. 인자가 없으면 adb 셸에서 도는 측정을 위해 폰을 깨워
 * 두기만 한다. 끝낼 때는 measure.sh 가 이 앱을 멈춘다.
 */
public final class ProbeService extends Service {
    private static final String CHANNEL = "probe";
    private static final long AWAKE_LIMIT_MS = 60 * 60 * 1000;

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        getSystemService(NotificationManager.class)
                .createNotificationChannel(new NotificationChannel(CHANNEL, "NPU 시험", NotificationManager.IMPORTANCE_LOW));
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("NPU 시험 중")
                .build();
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "npuprobe:measuring")
                .acquire(AWAKE_LIMIT_MS);
        String arguments = intent.getStringExtra("arguments");
        if (arguments != null) {
            new Thread(() -> measure(Arrays.asList(arguments.split(" ")))).start();
        }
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
