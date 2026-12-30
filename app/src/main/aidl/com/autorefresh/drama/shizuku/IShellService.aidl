package com.autorefresh.drama.shizuku;

import android.os.ParcelFileDescriptor;

interface IShellService {
    void destroy() = 16777114;

    String ping() = 1;

    int captureMainScreenToFd(in ParcelFileDescriptor outFd) = 2;

    int captureVirtualDisplayToFd(in ParcelFileDescriptor outFd) = 3;

    String swipeOnDisplay(int displayId, int x1, int y1, int x2, int y2, int durationMs) = 4;

    String tapOnDisplay(int displayId, int x, int y) = 5;

    String keyEventOnDisplay(int displayId, int keyCode) = 6;

    String getCurrentFocus() = 7;

    String listMiniProgramTasksJson() = 8;

    String createVirtualDisplay(int width, int height, int dpi, boolean tryTrusted) = 9;

    String destroyVirtualDisplay() = 10;

    String moveTaskToDisplay(int taskId, int displayId) = 11;

    String tryFreeformTask(int taskId) = 12;

    String setAudioFocusIgnored(String pkgName, boolean ignored) = 13;

    String setTargetPidMuted(int pid, boolean muted, boolean strongGuard) = 14;

    String inspectActiveAudioStreamsJson() = 15;

    String probeAudioIsolationCapability() = 16;

    String getSystemProperty(String key) = 17;

    String grantOverlayPermission(String pkgName) = 18;
}
