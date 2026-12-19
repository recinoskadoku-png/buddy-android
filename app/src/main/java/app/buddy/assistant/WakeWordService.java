package app.buddy.assistant;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.util.Log;

import app.buddy.assistant.wakeword.AudioCapture;
import app.buddy.assistant.wakeword.WakeWordEngine;

/** Offline wake-word listener. The microphone audio is processed locally and is not uploaded. */
public final class WakeWordService extends Service {
    private static final String TAG = "HeyJarvis";
    private static final String CHANNEL = "hey_jarvis";
    private static final int NOTIFICATION_ID = 7301;
    private static final String ACTION_STOP = "app.buddy.assistant.action.STOP_WAKE_WORD";
    private volatile boolean running;
    private AudioCapture capture;
    private WakeWordEngine engine;
    private Thread worker;
    private long lastTrigger;
    private int consecutive;

    public static void start(android.content.Context context) {
        Intent i = new Intent(context, WakeWordService.class);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i);
        else context.startService(i);
    }

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
        Notification n = notification();
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        else startForeground(NOTIFICATION_ID, n);
        running = true;
        worker = new Thread(this::runDetector, "HeyJarvisDetector");
        worker.start();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    private void runDetector() {
        try {
            engine = new WakeWordEngine(this);
            if (!engine.isLoaded()) {
                Log.e(TAG, "No se pudo cargar el modelo: " + engine.getErrorMessage());
                stopSelf();
                return;
            }
            int needed = engine.getAudioSamplesNeeded();
            boolean bufferReady = false;
            while (running) {
                if (Voice.listening()) {
                    stopCapture();
                    Thread.sleep(250);
                    continue;
                }
                if (capture == null) {
                    if (System.currentTimeMillis() - lastTrigger < 4500) {
                        Thread.sleep(250);
                        continue;
                    }
                    capture = new AudioCapture();
                    capture.start();
                    bufferReady = false;
                    Thread.sleep(350);
                    continue;
                }
                int pos = capture.getRingPos();
                if (!bufferReady) {
                    if (pos < needed) {
                        Thread.sleep(100);
                        continue;
                    }
                    bufferReady = true;
                }
                WakeWordEngine.DetectionResult result = engine.process(capture.readChunk(pos, needed));
                if (result != null && result.wakeWord != null
                        && "Hey Jarvis".equalsIgnoreCase(result.wakeWord)
                        && result.probability >= 0.82f) {
                    consecutive++;
                    if (consecutive >= 2 && System.currentTimeMillis() - lastTrigger > 6000) {
                        lastTrigger = System.currentTimeMillis();
                        consecutive = 0;
                        stopCapture();
                        new Handler(getMainLooper()).post(this::activateBuddy);
                    }
                } else {
                    consecutive = 0;
                }
                Thread.sleep(120);
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            Log.e(TAG, "Detector error", e);
            stopSelf();
        } finally {
            stopCapture();
            if (engine != null) engine.close();
        }
    }

    private void activateBuddy() {
        BuddyService buddy = BuddyService.get();
        if (buddy != null && buddy.bubble() != null) {
            buddy.bubble().assist();
        } else {
            Log.w(TAG, "Activa el servicio de accesibilidad de Buddy para recibir el comando de voz.");
        }
    }

    private void stopCapture() {
        AudioCapture c = capture;
        capture = null;
        if (c != null) c.stop();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CHANNEL, "Escucha Hey Jarvis", NotificationManager.IMPORTANCE_LOW);
            c.setDescription("Detección local de la palabra Hey Jarvis");
            getSystemService(NotificationManager.class).createNotificationChannel(c);
        }
    }

    private Notification notification() {
        Intent stop = new Intent(this, WakeWordService.class).setAction(ACTION_STOP);
        PendingIntent pi = PendingIntent.getService(this, 73, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return b.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Hey Jarvis está escuchando")
                .setContentText("Detección local activa · di «Hey Jarvis»")
                .setOngoing(true)
                .addAction(android.R.drawable.ic_media_pause, "Detener", pi)
                .build();
    }

    @Override public void onDestroy() {
        running = false;
        if (worker != null) worker.interrupt();
        stopCapture();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
