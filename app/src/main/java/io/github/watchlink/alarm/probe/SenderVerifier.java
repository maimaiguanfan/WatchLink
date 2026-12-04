package io.github.watchlink.alarm.probe;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

/** Receiver-side authentication using the scoped package name and OS-supplied UID. */
public final class SenderVerifier {
    private SenderVerifier() {}

    /** Verifies the scoped package is installed and has a valid application UID. */
    public static boolean trustedReminderTarget(Context context, TargetProfile profile) {
        return profile != null && authenticatedPackage(context, profile, profile.packageName, null) != null;
    }

    /** Verifies an incoming IPC sender against the currently installed scoped package UID. */
    public static boolean verifyReminderSender(Context context, TargetProfile profile, int uid, String pkg) {
        return authenticatedPackage(context, profile, pkg, uid) != null;
    }

    private static PackageInfo authenticatedPackage(Context context, TargetProfile profile, String pkg, Integer uid) {
        if (Build.VERSION.SDK_INT < 34 || profile == null || !profile.packageName.equals(pkg)) return null;
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(pkg, 0);
            if (info.applicationInfo == null) return null;
            int installedUid = info.applicationInfo.uid;
            return profile.matchesIdentity(pkg, uid == null ? installedUid : uid, installedUid) ? info : null;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return null;
        }
    }

}
