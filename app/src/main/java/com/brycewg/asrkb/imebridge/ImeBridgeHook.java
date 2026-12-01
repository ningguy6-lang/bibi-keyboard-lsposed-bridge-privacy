/*
 * Xposed entrypoint that bridges BiBi ASR text into a hooked input method.
 *
 * Module: lsposed-ime-bridge
 */
package com.brycewg.asrkb.imebridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Bundle;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class ImeBridgeHook implements IXposedHookLoadPackage {
    private static final String TAG = "BiBiImeBridge";
    private static final HookInstallGate HOOK_INSTALL_GATE = new HookInstallGate();
    private static final Map<InputMethodService, BridgeReceiver> RECEIVERS = new WeakHashMap<>();
    private static final Map<InputMethodService, CaptureRuntime> CAPTURE_RUNTIMES = new WeakHashMap<>();
    private static final AtomicLong EDITOR_GENERATION = new AtomicLong();

    private static WeakReference<InputMethodService> activeServiceRef = new WeakReference<>(null);
    private static BridgeEditorIdentity activeEditorIdentity;

    private static WeakReference<InputMethodService> visibleServiceRef = new WeakReference<>(null);

    private static BridgeVisualPrefs.VisualConfig appliedVisualConfig = BridgeVisualPrefs.defaults();
    private static boolean appliedConfigInitialized;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) return;
        if (BridgeContract.PACKAGE_OPEN_SOURCE.equals(lpparam.packageName) ||
            "com.brycewg.asrkb.imebridge".equals(lpparam.packageName)) {
            return;
        }

        if (!HOOK_INSTALL_GATE.tryInstall(lpparam.packageName)) {
            XposedBridge.log(TAG + ": skip duplicate hook install for " + lpparam.packageName +
                ", already installed for " + HOOK_INSTALL_GATE.getInstalledPackage());
            return;
        }
        try {
            XposedBridge.log(TAG + ": module " + BridgeContract.MODULE_VERSION +
                " loading for " + lpparam.packageName);
            hookInputMethodService();
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": failed to install hooks for " + lpparam.packageName + ": " + t.getClass().getSimpleName());
        }
    }

    private static void hookInputMethodService() {
        XposedHelpers.findAndHookMethod(InputMethodService.class, "onCreate", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                InputMethodService service = asImeService(param.thisObject);
                if (service == null) return;
                activeServiceRef = new WeakReference<>(service);
                registerBridgeReceiver(service, resolveHostPackage(service));
            }
        });

        XposedHelpers.findAndHookMethod(
            InputMethodService.class,
            "onStartInput",
            EditorInfo.class,
            boolean.class,
            new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    InputMethodService service = asImeService(param.thisObject);
                    if (service == null) return;
                    boolean restarting = param.args != null &&
                        param.args.length > 1 &&
                        Boolean.TRUE.equals(param.args[1]);
                    EditorInfo nextEditorInfo = param.args != null && param.args.length > 0
                        ? (EditorInfo) param.args[0]
                        : null;
                    BridgeEditorIdentity nextIdentity = editorIdentity(nextEditorInfo);
                    boolean editorChanged = BridgeEditorIdentity.shouldAdvance(
                        restarting,
                        activeEditorIdentity,
                        nextIdentity
                    );
                    if (editorChanged) EDITOR_GENERATION.incrementAndGet();
                    activeServiceRef = new WeakReference<>(service);
                    activeEditorIdentity = nextIdentity;
                    String hostPackage = resolveHostPackage(service);
                    registerBridgeReceiver(service, hostPackage);
                    if (BridgeVisualPrefs.shouldAttachCapture(
                        appliedConfigInitialized,
                        appliedVisualConfig.showRecordingArea
                    )) {
                        attachCaptureRuntime(service, hostPackage, appliedVisualConfig);
                    } else {
                        destroyCaptureRuntime(service);
                    }
                    if (editorChanged) {
                        resetBridgeReceiverPreview(service);
                    }
                }
            }
        );

        XposedHelpers.findAndHookMethod(InputMethodService.class, "onFinishInput", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                InputMethodService service = asImeService(param.thisObject);
                if (service == null || service != activeServiceRef.get()) return;
                EDITOR_GENERATION.incrementAndGet();
                resetBridgeReceiverPreview(service);
                cancelCaptureRuntime(service, "finish input");
                activeEditorIdentity = null;
            }
        });

        XposedHelpers.findAndHookMethod(InputMethodService.class, "onWindowShown", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                InputMethodService service = asImeService(param.thisObject);
                if (service == null) return;
                activeServiceRef = new WeakReference<>(service);
                String hostPackage = resolveHostPackage(service);
                applyRuntimeConfigOnWindowShown(service, hostPackage);
                updateWindowVisibility(service, true);
            }
        });

        XposedHelpers.findAndHookMethod(InputMethodService.class, "onWindowHidden", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                InputMethodService service = asImeService(param.thisObject);
                if (service == null) return;
                detachCaptureRuntime(service, "window hidden");
                updateWindowVisibility(service, false);
            }
        });

        XposedHelpers.findAndHookMethod(InputMethodService.class, "onDestroy", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                InputMethodService service = asImeService(param.thisObject);
                if (service == null) return;
                resetBridgeReceiverPreview(service);
                destroyCaptureRuntime(service);
                unregisterBridgeReceiver(service);
                updateWindowVisibility(service, false);
                if (service == activeServiceRef.get()) {
                    activeServiceRef = new WeakReference<>(null);
                    activeEditorIdentity = null;
                }
            }
        });
    }

    private static InputMethodService asImeService(Object value) {
        return value instanceof InputMethodService ? (InputMethodService) value : null;
    }

    private static BridgeEditorIdentity editorIdentity(EditorInfo editorInfo) {
        if (editorInfo == null) return null;
        return new BridgeEditorIdentity(
            editorInfo.packageName,
            editorInfo.fieldId,
            editorInfo.inputType,
            editorInfo.imeOptions
        );
    }

    private static String resolveHostPackage(InputMethodService service) {
        String servicePackage = null;
        try {
            if (service != null) servicePackage = service.getPackageName();
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": resolve host package from service failed: " + t.getClass().getSimpleName());
        }
        return HOOK_INSTALL_GATE.resolveHostPackage(servicePackage);
    }

    private static synchronized void applyRuntimeConfigOnWindowShown(
        InputMethodService service,
        String hostPackage
    ) {
        BridgeVisualPrefs.VisualConfig config = BridgeVisualPrefs.readForHook(service);
        registerBridgeReceiver(service, hostPackage);
        appliedVisualConfig = config;
        appliedConfigInitialized = true;
        if (!config.showRecordingArea) {
            destroyCaptureRuntime(service);
        } else {
            attachCaptureRuntime(service, hostPackage, config);
        }
    }

    private static synchronized void registerBridgeReceiver(InputMethodService service, String packageName) {
        if (service == null || RECEIVERS.containsKey(service)) return;
        try {
            PermissionInfo info = service.getPackageManager()
                .getPermissionInfo(BridgeContract.PERMISSION_OPEN_SOURCE, 0);
            if (!BridgeContract.PACKAGE_OPEN_SOURCE.equals(info.packageName) ||
                (info.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE) !=
                    PermissionInfo.PROTECTION_SIGNATURE) return;

            BridgeReceiver receiver = new BridgeReceiver(packageName);
            registerBridgeReceiverWithPermission(service, receiver, createBridgeIntentFilter(),
                BridgeContract.PERMISSION_OPEN_SOURCE);
            RECEIVERS.put(service, receiver);
        } catch (PackageManager.NameNotFoundException ignored) {
            // The companion app may not be installed yet.
        } catch (RuntimeException e) {
            XposedBridge.log(TAG + ": bridge receiver registration failed: " + e.getClass().getSimpleName());
        }
    }

    private static synchronized void attachCaptureRuntime(
        InputMethodService service,
        String packageName,
        BridgeVisualPrefs.VisualConfig visualConfig
    ) {
        if (service == null) return;
        CaptureRuntime runtime = CAPTURE_RUNTIMES.get(service);
        if (runtime == null) {
            runtime = new CaptureRuntime(service, packageName);
            CAPTURE_RUNTIMES.put(service, runtime);
        }
        runtime.setVisualConfig(visualConfig);
        runtime.attachLater();
    }

    private static synchronized void cancelCaptureRuntime(InputMethodService service, String reason) {
        CaptureRuntime runtime = service == null ? null : CAPTURE_RUNTIMES.get(service);
        if (runtime != null) runtime.cancel(reason);
    }

    private static synchronized void detachCaptureRuntime(InputMethodService service, String reason) {
        CaptureRuntime runtime = service == null ? null : CAPTURE_RUNTIMES.get(service);
        if (runtime != null) runtime.detach(reason);
    }

    private static synchronized void destroyCaptureRuntime(InputMethodService service) {
        CaptureRuntime runtime = service == null ? null : CAPTURE_RUNTIMES.remove(service);
        if (runtime != null) runtime.destroy();
    }

    private static synchronized CaptureRuntime getCaptureRuntime(InputMethodService service) {
        return service == null ? null : CAPTURE_RUNTIMES.get(service);
    }

    private static synchronized void notifyBridgeTerminal(
        InputMethodService service,
        String sessionId
    ) {
        CaptureRuntime runtime = getCaptureRuntime(service);
        if (runtime != null) runtime.onBridgeTerminal(sessionId);
    }

    private static IntentFilter createBridgeIntentFilter() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(BridgeContract.ACTION_QUERY_STATUS);
        filter.addAction(BridgeContract.ACTION_INSERT_TEXT);
        filter.addAction(BridgeContract.ACTION_BEGIN_SESSION);
        filter.addAction(BridgeContract.ACTION_CANCEL_SESSION);
        filter.addAction(BridgeContract.ACTION_SET_COMPOSING_TEXT);
        filter.addAction(BridgeContract.ACTION_FINISH_COMPOSING_TEXT);
        return filter;
    }

    private static void registerBridgeReceiverWithPermission(
        InputMethodService service,
        BridgeReceiver receiver,
        IntentFilter filter,
        String permission
    ) {
        if (Build.VERSION.SDK_INT >= 33) {
            service.registerReceiver(
                receiver,
                filter,
                permission,
                null,
                Context.RECEIVER_EXPORTED
            );
        } else {
            service.registerReceiver(receiver, filter, permission, null);
        }
    }

    private static synchronized void unregisterBridgeReceiver(InputMethodService service) {
        BridgeReceiver receiver = RECEIVERS.remove(service);
        if (receiver == null) return;
        try {
            service.unregisterReceiver(receiver);
        } catch (RuntimeException e) {
            XposedBridge.log(TAG + ": bridge receiver unregistration failed: " + e.getClass().getSimpleName());
        }
    }

    private static synchronized void resetBridgeReceiverPreview(InputMethodService service) {
        BridgeReceiver receiver = RECEIVERS.get(service);
        if (receiver != null) receiver.resetBridgeSessionState();
    }

    private static void updateWindowVisibility(InputMethodService service, boolean visible) {
        boolean wasVisible = service == visibleServiceRef.get();
        if (visible == wasVisible) return;
        visibleServiceRef = new WeakReference<>(visible ? service : null);
        try {
            Intent intent = new Intent(BridgeContract.ACTION_IME_WINDOW_VISIBILITY_CHANGED);
            intent.setPackage(BridgeContract.PACKAGE_OPEN_SOURCE);
            intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            intent.putExtra(BridgeContract.EXTRA_PROTOCOL_VERSION, BridgeContract.PROTOCOL_VERSION);
            intent.putExtra(BridgeContract.EXTRA_TARGET_PACKAGE, resolveHostPackage(service));
            intent.putExtra(BridgeContract.EXTRA_IME_WINDOW_VISIBLE, visible);
            service.sendBroadcast(intent, BridgeContract.PERMISSION_OPEN_SOURCE);
        } catch (RuntimeException e) {
            XposedBridge.log(TAG + ": IME visibility broadcast failed: " + e.getClass().getSimpleName());
        }
    }

    private static boolean isImeWindowVisible(InputMethodService service) {
        return service != null && (service == visibleServiceRef.get() || safeIsInputViewShown(service));
    }

    private static boolean safeIsInputViewShown(InputMethodService service) {
        if (service == null) return false;
        try {
            return service.isInputViewShown();
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": isInputViewShown failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean isSensitiveEditor() {
        return activeEditorIdentity != null && BridgeEditorPolicy.isSensitive(activeEditorIdentity.inputType);
    }

    private static final class CaptureRuntime implements
        ImeWindowCaptureHost.Listener,
        BridgeCaptureCoordinator.CaptureEnvironment,
        BridgeCaptureCoordinator.StatusListener {

        private final WeakReference<InputMethodService> serviceRef;
        private final String packageName;
        private final ImeWindowCaptureHost host;
        private final BridgeCaptureCoordinator coordinator;
        private BridgeVisualPrefs.VisualConfig visualConfig = BridgeVisualPrefs.defaults();
        private BridgeCaptureStatus hostStatus = BridgeCaptureStatus.unsupported("not attached");
        private BridgeCaptureStatus captureStatus = BridgeCaptureStatus.unsupported("not attached");

        CaptureRuntime(InputMethodService service, String packageName) {
            this.serviceRef = new WeakReference<>(service);
            this.packageName = packageName;
            this.host = new ImeWindowCaptureHost(this, packageName);
            this.coordinator = new BridgeCaptureCoordinator(
                this,
                new BridgePcmSessionClient(service),
                new PcmAudioRecorder(service),
                this
            );
        }

        void setVisualConfig(BridgeVisualPrefs.VisualConfig visualConfig) {
            this.visualConfig = visualConfig != null ? visualConfig : BridgeVisualPrefs.defaults();
            host.setVisualConfig(this.visualConfig);
            if (this.visualConfig.longPressSwitchIme) {
                coordinator.cancelActiveCapture("ime switch mode");
            }
        }

        void attachLater() {
            InputMethodService service = serviceRef.get();
            if (service != null) host.attachLater(service);
        }

        void cancel(String reason) {
            coordinator.cancelActiveCapture(reason);
            host.updateCaptureStatus(BridgeCaptureStatus.ready(reason));
        }

        void detach(String reason) {
            coordinator.cancelActiveCapture(reason);
            host.detach();
        }

        void destroy() {
            coordinator.destroy();
            host.detach();
        }

        void onBridgeTerminal(String sessionId) {
            coordinator.onBridgeTerminal(sessionId);
        }

        boolean supportsPcmRecording() {
            boolean hostReady = hostStatus.supportsPcmRecording() ||
                (host.isAttached() && isTransientHostUnsupported(hostStatus));
            return host.isAttached() &&
                hasInputConnection() &&
                !isSensitiveField() &&
                hostReady;
        }

        BridgeCaptureStatus currentStatus() {
            if (captureStatus != null && captureStatus.state == BridgeCaptureStatus.State.FAILED) {
                return captureStatus;
            }
            return hostStatus != null ? hostStatus : captureStatus;
        }

        @Override
        public void onCaptureHoldStarted() {
            if (visualConfig != null && visualConfig.longPressSwitchIme) return;
            coordinator.startCapture();
        }

        @Override
        public void onCaptureHoldReleased() {
            if (visualConfig != null && visualConfig.longPressSwitchIme) return;
            coordinator.finishCapture();
        }

        @Override
        public void onCaptureHoldCancelled() {
            if (visualConfig != null && visualConfig.longPressSwitchIme) return;
            coordinator.cancelActiveCapture("gesture cancelled");
        }

        @Override
        public void onImeSwitchRequested() {
            BridgeImeSwitcher.switchTo(serviceRef.get(), visualConfig.switchImeTargetId);
        }

        @Override
        public void onCaptureHostStatusChanged(BridgeCaptureStatus status) {
            hostStatus = status;
            if (status != null && status.state == BridgeCaptureStatus.State.READY) {
                coordinator.markReady(status.message);
            } else if (isTerminalHostUnsupported(status)) {
                coordinator.markUnsupported(status.message);
            }
        }

        private boolean isTerminalHostUnsupported(BridgeCaptureStatus status) {
            if (status == null || status.state != BridgeCaptureStatus.State.UNSUPPORTED) return false;
            String message = status.message == null ? "" : status.message;
            return message.startsWith("attach failed") ||
                "not attached".equals(message) ||
                "no input method service".equals(message) ||
                "unsupported ime window root".equals(message);
        }

        private boolean isTransientHostUnsupported(BridgeCaptureStatus status) {
            if (status == null || status.state != BridgeCaptureStatus.State.UNSUPPORTED) return false;
            return "ime window not ready".equals(status.message);
        }

        @Override
        public boolean hasInputConnection() {
            InputMethodService service = serviceRef.get();
            if (service == null) return false;
            try {
                return service.getCurrentInputConnection() != null;
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": capture getCurrentInputConnection failed for " +
                    packageName + ": " + t.getClass().getSimpleName());
                return false;
            }
        }

        @Override
        public boolean isSensitiveField() {
            return isSensitiveEditor();
        }

        @Override
        public void onCaptureStatusChanged(BridgeCaptureStatus status) {
            captureStatus = status;
            host.updateCaptureStatus(status);
            BridgeUserNotifier.showCaptureFailure(serviceRef.get(), status);
        }
    }

    private static final class BridgeReceiver extends BroadcastReceiver {
        private final String packageName;
        private boolean composingPreviewActive;
        private String activeSessionId;
        private long activeSessionEditorGeneration;
        private String currentOperation;
        private String lastOperation;
        private int lastResultCode;
        private String lastError;
        private String composingEditorPackageName;
        private int composingEditorFieldId;
        private int composingEditorInputType;
        private final BridgeComposingPreviewOwnership composingPreviewOwnership =
            new BridgeComposingPreviewOwnership();

        BridgeReceiver(String packageName) {
            this.packageName = packageName;
        }

        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                finish(BridgeContract.RESULT_BAD_REQUEST, "empty intent");
                return;
            }
            int protocol = intent.getIntExtra(BridgeContract.EXTRA_PROTOCOL_VERSION, 0);
            if (protocol != BridgeContract.PROTOCOL_VERSION) {
                finish(BridgeContract.RESULT_PROTOCOL_MISMATCH, "protocol mismatch");
                return;
            }

            String action = intent.getAction();
            currentOperation = action;
            if (BridgeContract.ACTION_QUERY_STATUS.equals(action)) {
                handleQueryStatus();
            } else if (BridgeContract.ACTION_BEGIN_SESSION.equals(action)) {
                handleBeginSession(intent);
            } else if (BridgeContract.ACTION_CANCEL_SESSION.equals(action)) {
                handleCancelSession(intent);
            } else if (BridgeContract.ACTION_INSERT_TEXT.equals(action)) {
                handleInsertText(intent);
            } else if (BridgeContract.ACTION_SET_COMPOSING_TEXT.equals(action)) {
                handleSetComposingText(intent);
            } else if (BridgeContract.ACTION_FINISH_COMPOSING_TEXT.equals(action)) {
                handleFinishComposingText(intent);
            } else {
                finish(BridgeContract.RESULT_BAD_REQUEST, "unknown action");
            }
        }

        private void handleQueryStatus() {
            InputMethodService service = activeServiceRef.get();
            InputConnection inputConnection = getInputConnection(service);
            Bundle extras = new Bundle();
            fillStatusExtras(extras, service, inputConnection);
            setResultExtras(extras);
            finish(BridgeContract.RESULT_OK, "ready");
        }

        private void handleBeginSession(Intent intent) {
            String sessionId = intent.getStringExtra(BridgeContract.EXTRA_SESSION_ID);
            if (sessionId == null || sessionId.length() == 0) {
                finish(BridgeContract.RESULT_BAD_REQUEST, "empty session id");
                return;
            }
            if (isSensitiveEditor()) {
                finish(BridgeContract.RESULT_SENSITIVE_FIELD, "sensitive field");
                return;
            }

            InputMethodService service = activeServiceRef.get();
            if (service == null) {
                finish(BridgeContract.RESULT_NO_ACTIVE_IME, "no active ime");
                return;
            }

            InputConnection inputConnection = getInputConnection(service);
            if (inputConnection == null) {
                finish(BridgeContract.RESULT_NO_INPUT_CONNECTION, "no input connection");
                return;
            }

            clearComposingPreviewIfOwned(inputConnection);
            activeSessionId = sessionId;
            activeSessionEditorGeneration = EDITOR_GENERATION.get();
            finish(BridgeContract.RESULT_OK, "session started");
        }

        private void handleCancelSession(Intent intent) {
            String sessionId = intent.getStringExtra(BridgeContract.EXTRA_SESSION_ID);
            if (!isSessionAccepted(sessionId)) {
                finish(BridgeContract.RESULT_SESSION_MISMATCH, "session mismatch");
                return;
            }

            InputMethodService service = activeServiceRef.get();
            InputConnection inputConnection = getInputConnection(service);
            boolean ok = inputConnection == null || clearComposingPreviewIfOwned(inputConnection);
            activeSessionId = null;
            activeSessionEditorGeneration = 0L;
            if (ok) {
                finish(BridgeContract.RESULT_OK, "session cancelled");
            } else {
                finish(BridgeContract.RESULT_COMPOSING_FAILED, "cancel composing failed");
            }
            notifyBridgeTerminal(service, sessionId);
        }

        private void handleInsertText(Intent intent) {
            String sessionId = intent.getStringExtra(BridgeContract.EXTRA_SESSION_ID);
            if (!isSessionAccepted(sessionId)) {
                finish(BridgeContract.RESULT_SESSION_MISMATCH, "session mismatch");
                return;
            }

            CharSequence value = intent.getCharSequenceExtra(BridgeContract.EXTRA_TEXT);
            if (value == null || value.length() == 0) {
                finish(BridgeContract.RESULT_BAD_REQUEST, "empty text");
                return;
            }
            if (isSensitiveEditor()) {
                finish(BridgeContract.RESULT_SENSITIVE_FIELD, "sensitive field");
                return;
            }

            InputMethodService service = activeServiceRef.get();
            if (service == null) {
                finish(BridgeContract.RESULT_NO_ACTIVE_IME, "no active ime");
                return;
            }

            InputConnection inputConnection = getInputConnection(service);
            if (inputConnection == null) {
                finish(BridgeContract.RESULT_NO_INPUT_CONNECTION, "no input connection");
                return;
            }

            int cursorPosition = intent.getIntExtra(BridgeContract.EXTRA_CURSOR_POSITION, 1);
            boolean ok;
            try {
                if (composingPreviewActive) {
                    if (isComposingPreviewForActiveEditor()) {
                        ok = composingPreviewOwnership.replaceAndFinish(
                            inputConnection,
                            EDITOR_GENERATION.get(),
                            value,
                            cursorPosition
                        );
                        if (ok) resetComposingPreviewState();
                    } else {
                        resetComposingPreviewState();
                        ok = inputConnection.commitText(value, cursorPosition);
                    }
                } else {
                    ok = inputConnection.commitText(value, cursorPosition);
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": insert text failed: " + t.getClass().getSimpleName());
                ok = false;
            }
            if (ok && sessionId != null && sessionId.length() > 0) {
                activeSessionId = null;
                activeSessionEditorGeneration = 0L;
            }
            finish(ok ? BridgeContract.RESULT_OK : BridgeContract.RESULT_COMMIT_FAILED, ok ? "ok" : "commit failed");
            notifyBridgeTerminal(service, sessionId);
        }

        private void handleSetComposingText(Intent intent) {
            String sessionId = intent.getStringExtra(BridgeContract.EXTRA_SESSION_ID);
            if (!isSessionAccepted(sessionId)) {
                finish(BridgeContract.RESULT_SESSION_MISMATCH, "session mismatch");
                return;
            }

            CharSequence value = intent.getCharSequenceExtra(BridgeContract.EXTRA_TEXT);
            if (value == null) value = "";
            if (isSensitiveEditor()) {
                finish(BridgeContract.RESULT_SENSITIVE_FIELD, "sensitive field");
                return;
            }

            InputMethodService service = activeServiceRef.get();
            if (service == null) {
                finish(BridgeContract.RESULT_NO_ACTIVE_IME, "no active ime");
                return;
            }

            InputConnection inputConnection = getInputConnection(service);
            if (inputConnection == null) {
                finish(BridgeContract.RESULT_NO_INPUT_CONNECTION, "no input connection");
                return;
            }

            int cursorPosition = intent.getIntExtra(BridgeContract.EXTRA_CURSOR_POSITION, 1);
            boolean ok;
            try {
                if (value.length() == 0) {
                    ok = composingPreviewOwnership.clear(
                        inputConnection,
                        EDITOR_GENERATION.get()
                    );
                } else {
                    ok = composingPreviewOwnership.setPreview(
                        inputConnection,
                        EDITOR_GENERATION.get(),
                        value,
                        cursorPosition
                    );
                }
                if (ok) {
                    if (value.length() > 0) {
                        rememberComposingEditor(activeEditorIdentity);
                    } else {
                        resetComposingPreviewState();
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": setComposingText failed: " + t.getClass().getSimpleName());
                ok = false;
            }
            finish(
                ok ? BridgeContract.RESULT_OK : BridgeContract.RESULT_COMPOSING_FAILED,
                ok ? "ok" : "set composing failed"
            );
        }

        private void handleFinishComposingText(Intent intent) {
            String sessionId = intent.getStringExtra(BridgeContract.EXTRA_SESSION_ID);
            if (!isSessionAccepted(sessionId)) {
                finish(BridgeContract.RESULT_SESSION_MISMATCH, "session mismatch");
                return;
            }

            InputMethodService service = activeServiceRef.get();
            if (service == null) {
                finish(BridgeContract.RESULT_NO_ACTIVE_IME, "no active ime");
                return;
            }

            InputConnection inputConnection = getInputConnection(service);
            if (inputConnection == null) {
                finish(BridgeContract.RESULT_NO_INPUT_CONNECTION, "no input connection");
                return;
            }

            boolean ok;
            try {
                ok = inputConnection.finishComposingText();
                if (ok) resetComposingPreviewState();
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": finishComposingText failed: " + t.getClass().getSimpleName());
                ok = false;
            }
            if (ok && sessionId != null && sessionId.length() > 0) {
                activeSessionId = null;
                activeSessionEditorGeneration = 0L;
            }
            finish(
                ok ? BridgeContract.RESULT_OK : BridgeContract.RESULT_COMPOSING_FAILED,
                ok ? "ok" : "finish composing failed"
            );
        }

        private boolean isSessionAccepted(String sessionId) {
            return BridgeSessionGate.accepts(
                activeSessionId,
                sessionId,
                activeSessionEditorGeneration,
                EDITOR_GENERATION.get()
            );
        }

        private boolean clearComposingPreviewIfOwned(InputConnection inputConnection) {
            if (inputConnection == null) return false;
            if (!composingPreviewActive) {
                resetComposingPreviewState();
                return true;
            }
            if (!isComposingPreviewForActiveEditor()) {
                resetComposingPreviewState();
                return true;
            }
            try {
                boolean ok = composingPreviewOwnership.clear(
                    inputConnection,
                    EDITOR_GENERATION.get()
                );
                resetComposingPreviewState();
                return ok;
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": clear composing preview failed: " + t.getClass().getSimpleName());
                resetComposingPreviewState();
                return false;
            }
        }

        private InputConnection getInputConnection(InputMethodService service) {
            if (service == null) return null;
            try {
                return service.getCurrentInputConnection();
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": getCurrentInputConnection failed: " + t.getClass().getSimpleName());
                return null;
            }
        }

        private void rememberComposingEditor(BridgeEditorIdentity editor) {
            composingPreviewActive = true;
            composingEditorPackageName = editor != null ? editor.packageName : null;
            composingEditorFieldId = editor != null ? editor.fieldId : 0;
            composingEditorInputType = editor != null ? editor.inputType : 0;
        }

        private boolean isComposingPreviewForActiveEditor() {
            if (!composingPreviewActive || activeEditorIdentity == null) return false;
            if (composingEditorFieldId != activeEditorIdentity.fieldId) return false;
            if (composingEditorInputType != activeEditorIdentity.inputType) return false;
            if (composingEditorPackageName == null) return activeEditorIdentity.packageName == null;
            return composingEditorPackageName.equals(activeEditorIdentity.packageName);
        }

        void resetComposingPreviewState() {
            composingPreviewActive = false;
            composingEditorPackageName = null;
            composingEditorFieldId = 0;
            composingEditorInputType = 0;
            composingPreviewOwnership.reset();
        }

        void resetBridgeSessionState() {
            activeSessionId = null;
            activeSessionEditorGeneration = 0L;
            resetComposingPreviewState();
        }

        private void fillStatusExtras(Bundle extras, InputMethodService service, InputConnection inputConnection) {
            CaptureRuntime captureRuntime = getCaptureRuntime(service);
            extras.putString(BridgeContract.EXTRA_TARGET_PACKAGE, packageName);
            extras.putString(BridgeContract.EXTRA_MODULE_VERSION, BridgeContract.MODULE_VERSION);
            extras.putBoolean(BridgeContract.EXTRA_HAS_INPUT_CONNECTION, inputConnection != null);
            extras.putBoolean(BridgeContract.EXTRA_IS_SENSITIVE_FIELD, isSensitiveEditor());
            extras.putBoolean(BridgeContract.EXTRA_IME_WINDOW_VISIBLE, isImeWindowVisible(service));
            extras.putBoolean(BridgeContract.EXTRA_SUPPORTS_INSERT_TEXT, true);
            extras.putBoolean(BridgeContract.EXTRA_SUPPORTS_COMPOSING_PREVIEW, true);
            extras.putBoolean(BridgeContract.EXTRA_SUPPORTS_FINISH_COMPOSING_TEXT, true);
            extras.putBoolean(BridgeContract.EXTRA_SUPPORTS_SESSIONS, true);
            extras.putBoolean(
                BridgeContract.EXTRA_SUPPORTS_PCM_RECORDING,
                captureRuntime != null && captureRuntime.supportsPcmRecording()
            );
            if (activeSessionId != null) {
                extras.putString(BridgeContract.EXTRA_ACTIVE_SESSION_ID, activeSessionId);
            }
            if (lastOperation != null) {
                extras.putString(BridgeContract.EXTRA_LAST_OPERATION, lastOperation);
                extras.putInt(BridgeContract.EXTRA_LAST_RESULT_CODE, lastResultCode);
            }
            if (lastError != null && lastError.length() > 0) {
                extras.putString(BridgeContract.EXTRA_LAST_ERROR, lastError);
            } else if (captureRuntime != null) {
                BridgeCaptureStatus captureStatus = captureRuntime.currentStatus();
                if (captureStatus != null &&
                    captureStatus.message != null &&
                    captureStatus.message.length() > 0 &&
                    captureStatus.state != BridgeCaptureStatus.State.READY) {
                    extras.putString(BridgeContract.EXTRA_LAST_ERROR, captureStatus.message);
                }
            }
        }

        private void finish(int code, String message) {
            Bundle extras = getResultExtras(true);
            InputMethodService service = activeServiceRef.get();
            fillStatusExtras(extras, service, getInputConnection(service));
            extras.putString(BridgeContract.EXTRA_MESSAGE, message);
            lastOperation = currentOperation;
            lastResultCode = code;
            lastError = code == BridgeContract.RESULT_OK ? "" : message;
            if (lastOperation != null) {
                extras.putString(BridgeContract.EXTRA_LAST_OPERATION, lastOperation);
                extras.putInt(BridgeContract.EXTRA_LAST_RESULT_CODE, lastResultCode);
            }
            if (lastError.length() > 0) {
                extras.putString(BridgeContract.EXTRA_LAST_ERROR, lastError);
            }
            setResultCode(code);
            setResultData(message);
            setResultExtras(extras);
        }
    }
}
