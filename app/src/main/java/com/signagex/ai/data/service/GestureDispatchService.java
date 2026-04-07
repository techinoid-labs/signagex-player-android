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

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getPackageName() == null) return;

        if (getRootInActiveWindow() == null) return;

        AccessibilityNodeInfo node = getRootInActiveWindow();

        if (node == null) return;

        // todo auto projection permissions
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo childNode = node.getChild(i);

            if (childNode != null && childNode.getText() != null) {
                Log.d(TAG, childNode.getText().toString() + " : " + childNode.getPackageName());

                if (childNode.getText().toString().equals("Start recording or casting with SignageX AI?") || childNode.getText().toString().equals("Exposing sensitive info during casting/recording")) {
                    List<AccessibilityNodeInfo> start = node.findAccessibilityNodeInfosByViewId("android:id/button1");
                    if (!start.isEmpty()) {
                        Log.d(TAG, "clicked successfully ....!");
                        start.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK);
                        break;
                    }
                }

                if (childNode.getText().toString().equals("Do you want to install this application?") || childNode.getText().toString().equals("Do you want to install an update to this existing application? Your existing data will not be lost.")) {
                    List<AccessibilityNodeInfo> start = node.findAccessibilityNodeInfosByViewId("android:id/button1");
                    if (!start.isEmpty()) {
                        start.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK);
                        break;
                    }
                }
            }
        }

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
