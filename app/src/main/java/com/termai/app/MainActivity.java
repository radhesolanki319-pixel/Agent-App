package com.termai.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;

import java.nio.charset.StandardCharsets;

/**
 * Minimal single-activity terminal: on first launch it extracts the embedded
 * bootstrap into the app prefix, then starts a bash login shell in a
 * TerminalView. Freshly written for Agent App on top of the official
 * termux terminal-emulator / terminal-view libraries.
 */
public final class MainActivity extends Activity implements TerminalSessionClient, TerminalViewClient {

    private static final String TAG = "AgentApp";

    private TerminalView mTerminalView;
    private TextView mStatusView;
    private TerminalSession mSession;
    private int mFontSizePx;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        mTerminalView = new TerminalView(this, null);
        mTerminalView.setTerminalViewClient(this);
        mFontSizePx = (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 14, getResources().getDisplayMetrics());
        mTerminalView.setTextSize(mFontSizePx);
        root.addView(mTerminalView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        mStatusView = new TextView(this);
        mStatusView.setTextColor(Color.WHITE);
        mStatusView.setBackgroundColor(0xCC222222);
        mStatusView.setGravity(Gravity.CENTER);
        mStatusView.setPadding(32, 24, 32, 24);
        mStatusView.setText("Setting up the environment… (first launch takes a little while)");
        FrameLayout.LayoutParams statusParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        statusParams.gravity = Gravity.TOP;
        root.addView(mStatusView, statusParams);

        setContentView(root);

        new Thread(() -> {
            BootstrapInstaller.Result result = BootstrapInstaller.ensureInstalled(this);
            runOnUiThread(() -> {
                if (result.success) {
                    startSession();
                } else {
                    mStatusView.setText("Setup failed: " + result.message + "\nRestart the app to try again.");
                }
            });
        }, "bootstrap-installer").start();
    }

    private void startSession() {
        String prefix = BootstrapInstaller.prefixPath(this);
        String home = BootstrapInstaller.homePath(this);
        String bash = prefix + "/bin/bash";

        String[] env = {
                "TERM=xterm-256color",
                "HOME=" + home,
                "PREFIX=" + prefix,
                "PATH=" + prefix + "/bin",
                "LD_LIBRARY_PATH=" + prefix + "/lib",
                "TMPDIR=" + prefix + "/tmp",
                "LANG=en_US.UTF-8",
                "SHELL=" + bash,
        };
        // argv[0] with a leading '-' makes bash a login shell, so
        // $PREFIX/etc/profile (and profile.d hooks) run at start.
        String[] args = {"-bash"};

        mSession = new TerminalSession(bash, home, args, env, 2000, this);
        mTerminalView.attachSession(mSession);
        mStatusView.setVisibility(View.GONE);
        mTerminalView.requestFocus();
        showKeyboard();
    }

    private void showKeyboard() {
        mTerminalView.post(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(mTerminalView, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (mSession != null && mSession.isRunning()) {
            mSession.finishIfRunning();
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // TerminalSessionClient
    // ------------------------------------------------------------------

    @Override
    public void onTextChanged(TerminalSession changedSession) {
        if (changedSession == mSession) {
            mTerminalView.onScreenUpdated();
        }
    }

    @Override
    public void onTitleChanged(TerminalSession changedSession) {
        if (changedSession == mSession && changedSession.getTitle() != null) {
            setTitle(changedSession.getTitle());
        }
    }

    @Override
    public void onSessionFinished(TerminalSession finishedSession) {
        if (finishedSession != mSession) return;
        runOnUiThread(() -> {
            mStatusView.setText("Shell exited (code " + finishedSession.getExitStatus()
                    + "). Tap here to restart.");
            mStatusView.setVisibility(View.VISIBLE);
            mStatusView.setOnClickListener(v -> {
                mStatusView.setOnClickListener(null);
                startSession();
            });
        });
    }

    @Override
    public void onCopyTextToClipboard(TerminalSession session, String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(null, text));
        }
    }

    @Override
    public void onPasteTextFromClipboard(TerminalSession session) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null || mSession == null) return;
        ClipData clip = clipboard.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0) {
            CharSequence text = clip.getItemAt(0).coerceToText(this);
            if (text != null) {
                byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
                mSession.write(bytes, 0, bytes.length);
            }
        }
    }

    @Override
    public void onBell(TerminalSession session) {
        // Minimal: no bell feedback in v1.
    }

    @Override
    public void onColorsChanged(TerminalSession session) {
        mTerminalView.onScreenUpdated();
    }

    @Override
    public void onTerminalCursorStateChange(boolean state) {
    }

    @Override
    public void setTerminalShellPid(TerminalSession session, int pid) {
        Log.i(TAG, "shell pid: " + pid);
    }

    @Override
    public Integer getTerminalCursorStyle() {
        return null; // library default (block)
    }

    // ------------------------------------------------------------------
    // TerminalViewClient
    // ------------------------------------------------------------------

    @Override
    public float onScale(float scale) {
        // Pinch-to-zoom (upstream termux-app pattern): once the cumulative
        // gesture factor passes a threshold, step the font size and reset
        // the factor so zooming continues smoothly.
        if (scale < 0.9f || scale > 1.1f) {
            int newSize = mFontSizePx + (scale > 1.0f ? 2 : -2);
            mFontSizePx = Math.max(16, Math.min(newSize, 96));
            mTerminalView.setTextSize(mFontSizePx);
            return 1.0f;
        }
        return scale;
    }

    @Override
    public void onSingleTapUp(MotionEvent e) {
        showKeyboard();
    }

    @Override
    public boolean shouldBackButtonBeMappedToEscape() {
        return false;
    }

    @Override
    public boolean shouldEnforceCharBasedInput() {
        return true;
    }

    @Override
    public boolean shouldUseCtrlSpaceWorkaround() {
        return false;
    }

    @Override
    public boolean isTerminalViewSelected() {
        return true;
    }

    @Override
    public void copyModeChanged(boolean copyMode) {
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session) {
        return false;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent e) {
        return false;
    }

    @Override
    public boolean onLongPress(MotionEvent event) {
        return false;
    }

    @Override
    public boolean readControlKey() {
        return false;
    }

    @Override
    public boolean readAltKey() {
        return false;
    }

    @Override
    public boolean readShiftKey() {
        return false;
    }

    @Override
    public boolean readFnKey() {
        return false;
    }

    @Override
    public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
        return false;
    }

    @Override
    public void onEmulatorSet() {
    }

    // ------------------------------------------------------------------
    // Shared logging callbacks (both client interfaces)
    // ------------------------------------------------------------------

    @Override
    public void logError(String tag, String message) {
        Log.e(tag, message);
    }

    @Override
    public void logWarn(String tag, String message) {
        Log.w(tag, message);
    }

    @Override
    public void logInfo(String tag, String message) {
        Log.i(tag, message);
    }

    @Override
    public void logDebug(String tag, String message) {
        Log.d(tag, message);
    }

    @Override
    public void logVerbose(String tag, String message) {
        Log.v(tag, message);
    }

    @Override
    public void logStackTraceWithMessage(String tag, String message, Exception e) {
        Log.e(tag, message, e);
    }

    @Override
    public void logStackTrace(String tag, Exception e) {
        Log.e(tag, "stack trace", e);
    }
}
