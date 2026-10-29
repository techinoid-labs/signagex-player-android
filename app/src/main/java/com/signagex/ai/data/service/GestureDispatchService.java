package com.signagex.ai.data.service;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.Service;
import android.content.Intent;
import android.graphics.Path;
import android.os.Bundle;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class GestureDispatchService extends AccessibilityService {
    private final static String TAG = GestureDispatchService.class.getSimpleName();
    private static GestureDispatchService instance;
    private final Map<Integer, PasswordText> passwordTexts = new HashMap<>();

    public static GestureDispatchService getInstance() {
        return instance;
    }

    // Package-installer dialog messages we auto-confirm.
    private static final String[] INSTALL_CONSENT_TEXTS = {
            "Do you want to install this application?",
            "Do you want to install an update to this existing application? Your existing data will not be lost.",
    };

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;

        // SGX: Auto-confirm the MediaProjection screen-capture consent.
        // Detect it by STRUCTURE, not message wording — the wording is version/locale
        // specific (Android 7+ says "Start recording or casting with SignageX AI?",
        // Android 5.1 says "SignageX AI will start capturing everything..."), so the old
        // text match never fired on 5.1 and the consent stayed on screen as a black
        // overlay covering the player. The systemui activity class and its "remember"
        // checkbox id are stable across versions and languages.
        boolean isProjectionConsent =
                hasNode(root, "com.android.systemui:id/remember")
                        || String.valueOf(event.getClassName()).contains("MediaProjectionPermissionActivity");

        if (isProjectionConsent) {
            // Tick "Don't show again" so the consent stops reappearing every session.
            List<AccessibilityNodeInfo> remember =
                    root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/remember");
            if (remember != null && !remember.isEmpty() && remember.get(0) != null && !remember.get(0).isChecked()) {
                remember.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            clickById(root, "android:id/button1"); // "Start now"
            return;
        }

        // Package installer consent (search the whole subtree, not just direct children).
        if (containsAnyText(root, INSTALL_CONSENT_TEXTS)) {
            clickById(root, "android:id/button1");
        }
    }

    private boolean hasNode(AccessibilityNodeInfo root, String viewId) {
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
        return nodes != null && !nodes.isEmpty();
    }

    private void clickById(AccessibilityNodeInfo root, String viewId) {
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
        if (nodes != null && !nodes.isEmpty() && nodes.get(0) != null) {
            Log.d(TAG, "Auto-confirming dialog via " + viewId);
            nodes.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
    }

    private boolean containsAnyText(AccessibilityNodeInfo root, String[] texts) {
        for (String text : texts) {
            List<AccessibilityNodeInfo> matches = root.findAccessibilityNodeInfosByText(text);
            if (matches != null && !matches.isEmpty()) return true;
        }
        return false;
    }

    @Override
    public void onInterrupt() {
        Log.d(TAG, "onInterrupt: ");
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.d(TAG, "onServiceConnected: ");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return Service.START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        instance = null;
        Log.d(TAG, "onDestroy: ");
    }

    public void simulateGesture(Integer x1, Integer y1, Integer x2, Integer y2, int duration) {
        if (android.os.Build.VERSION.SDK_INT < 24) {
            Log.w(TAG, "Accessibility gestures require Android 7 or newer");
            return;
        }
        GestureDescription.Builder gestureBuilder = new GestureDescription.Builder();
        if (x2 == null || y2 == null) {
            // Tap
            Path clickPath = new Path();
            clickPath.moveTo(x1, y1);
            GestureDescription.StrokeDescription clickStroke = new GestureDescription.StrokeDescription(clickPath, 0, duration);
            gestureBuilder.addStroke(clickStroke);
            Log.d(TAG, "Simulating a gesture: tap, x1=" + x1 + ", y1=" + y1 + ", duration=" + duration);
        } else {
            // Swipe
            Path clickPath = new Path();
            clickPath.moveTo(x1, y1);
            clickPath.lineTo(x2, y2);
            GestureDescription.StrokeDescription clickStroke = new GestureDescription.StrokeDescription(clickPath, 0, duration);
            gestureBuilder.addStroke(clickStroke);
            Log.d(TAG, "Simulating a gesture: swipe, x1=" + x1 + ", y1=" + y1 + ", x2=" + x2 + ", y2=" + y2 + ", duration=" + duration);
        }
        boolean result = dispatchGesture(gestureBuilder.build(), null, null);
        Log.d(TAG, "Gesture dispatched, result=" + result);
    }

    private void savePasswordText(AccessibilityNodeInfo node, String text) {
        passwordTexts.put(node.getWindowId(), new PasswordText(text));
    }

    void enterText(String text) {
        AccessibilityNodeInfo nodeRoot = getRootInActiveWindow();
        if (nodeRoot != null) {
            AccessibilityNodeInfo nodeFocused = findFocusedField(nodeRoot);
            if (nodeFocused != null) {
//                CharSequence existingText = getExistingText(nodeFocused);
                String newText = "";
                int selectionStart = nodeFocused.getTextSelectionStart();
                int selectionEnd = nodeFocused.getTextSelectionEnd();
                boolean typeInMiddle = false;
                if (selectionStart > -1) {
                    newText.length();
                }
                newText += text;
                Bundle arguments = new Bundle();
                arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText);
                nodeFocused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT.getId(), arguments);
                if (typeInMiddle) {
                    arguments = new Bundle();
                    arguments.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, selectionStart + text.length());
                    arguments.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, selectionStart + text.length());
                    nodeFocused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_SELECTION.getId(), arguments);
                }
                if (nodeFocused.isPassword()) {
                    savePasswordText(nodeFocused, newText);
                }
            }
        }
    }

    private AccessibilityNodeInfo findFocusedField(AccessibilityNodeInfo node) {
        if (node.isEditable() && node.isFocused()) {
            return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo nodeChild = node.getChild(i);
            AccessibilityNodeInfo nodeFocused = findFocusedField(nodeChild);
            if (nodeFocused != null) {
                return nodeFocused;
            }
        }
        return null;
    }

    private static class PasswordText {
        public long timestamp;
        public String text;

        public PasswordText(String text) {
            this.text = text;
            this.timestamp = System.currentTimeMillis();
        }

        public boolean isExpired() {
            return timestamp < System.currentTimeMillis() - 300000;
        }
    }
}
