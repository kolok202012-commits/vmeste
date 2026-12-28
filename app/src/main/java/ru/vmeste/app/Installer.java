package ru.vmeste.app;

import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;
import java.io.*;

/**
 * Ставит скачанное обновление. Android спросит подтверждение в первый раз; на Android 12
 * и новее следующие обновления могут ставиться без системного окна.
 */
public final class Installer extends BroadcastReceiver {
    /** false: сначала нужно разрешить установку из этого приложения, открыты настройки. */
    static boolean allowed(Context c) {
        if (c.getPackageManager().canRequestPackageInstalls()) return true;
        c.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + c.getPackageName())));
        return false;
    }

    static int current(Context c) throws Exception {
        return (int) c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode() - 100;
    }

    /** Скачивает и передаёт системе. Медленно: не в главном потоке. */
    static void install(Context c, Update update) throws Exception {
        File apk = new File(c.getCacheDir(), "update.apk");
        update.download(apk);
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("vmeste", 0, apk.length())) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getBroadcast(c, id, new Intent(c, Installer.class), flags).getIntentSender());
        } finally {
            apk.delete();
        }
    }

    @Override public void onReceive(Context c, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
            Toast.makeText(c, "Обновление не установилось", Toast.LENGTH_LONG).show();
        }
    }
}
