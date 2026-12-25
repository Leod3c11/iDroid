// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/**
 * Displays a live {@link VncClient} framebuffer full-screen with aspect-preserving scaling,
 * direct touch-to-absolute-pointer mapping, two-finger scrolling, and soft/hardware keyboard
 * forwarding via X11 keysyms.
 */
final class VmDisplayView extends View {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect dst = new Rect();
    private volatile VncClient client;
    private float twoFingerLastY;
    private boolean twoFingerScrolling;

    VmDisplayView(Context context) {
        super(context);
        setBackgroundColor(Color.BLACK);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    void setClient(VncClient client) {
        this.client = client;
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(Color.BLACK);
        VncClient c = client;
        if (c == null) return;
        int fw = c.width();
        int fh = c.height();
        int vw = getWidth();
        int vh = getHeight();
        if (fw <= 0 || fh <= 0 || vw <= 0 || vh <= 0) return;

        computeDstRect(vw, vh, fw, fh, dst);
        c.drawTo(canvas, dst, paint);
    }

    private static void computeDstRect(int vw, int vh, int fw, int fh, Rect out) {
        float scale = Math.min((float) vw / fw, (float) vh / fh);
        int dw = Math.max(1, Math.round(fw * scale));
        int dh = Math.max(1, Math.round(fh * scale));
        int left = (vw - dw) / 2;
        int top = (vh - dh) / 2;
        out.set(left, top, left + dw, top + dh);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        VncClient c = client;
        if (c == null) return false;
        int fw = c.width();
        int fh = c.height();
        if (fw <= 0 || fh <= 0 || dst.width() <= 0 || dst.height() <= 0) return false;

        int action = e.getActionMasked();
        if (e.getPointerCount() >= 2) {
            float avgY = (e.getY(0) + e.getY(1)) * 0.5f;
            if (!twoFingerScrolling) {
                twoFingerScrolling = true;
                twoFingerLastY = avgY;
                int gx = mapX(e.getX(0), fw);
                int gy = mapY(e.getY(0), fh);
                c.sendPointer(gx, gy, 0);
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dy = avgY - twoFingerLastY;
                if (Math.abs(dy) >= 24f) {
                    int gx = mapX(e.getX(0), fw);
                    int gy = mapY(e.getY(0), fh);
                    int btn = dy > 0 ? (1 << 3) : (1 << 4); // wheel up / down
                    c.sendPointer(gx, gy, btn);
                    c.sendPointer(gx, gy, 0);
                    twoFingerLastY = avgY;
                }
            }
            return true;
        }

        if (twoFingerScrolling) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                twoFingerScrolling = false;
            }
            return true;
        }

        int gx = mapX(e.getX(), fw);
        int gy = mapY(e.getY(), fh);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            c.sendPointer(gx, gy, 1);
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            c.sendPointer(gx, gy, 0);
            return true;
        }
        return super.onTouchEvent(e);
    }

    private int mapX(float vx, int fw) {
        float rel = (vx - dst.left) / (float) dst.width();
        return Math.max(0, Math.min(fw - 1, Math.round(rel * fw)));
    }

    private int mapY(float vy, int fh) {
        float rel = (vy - dst.top) / (float) dst.height();
        return Math.max(0, Math.min(fh - 1, Math.round(rel * fh)));
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_ACTION_NONE;
        return new BaseInputConnection(this, false) {
            @Override
            public boolean commitText(CharSequence text, int newCursorPosition) {
                VncClient c = client;
                if (c != null && text != null) {
                    for (int i = 0; i < text.length(); i++) {
                        int ks = unicodeToKeysym(text.charAt(i));
                        if (ks != 0) {
                            c.sendKey(ks, true);
                            c.sendKey(ks, false);
                        }
                    }
                }
                return true;
            }

            @Override
            public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                VncClient c = client;
                if (c != null && beforeLength > 0) {
                    for (int i = 0; i < beforeLength; i++) {
                        c.sendKey(0xFF08, true); // BackSpace
                        c.sendKey(0xFF08, false);
                    }
                }
                return true;
            }

            @Override
            public boolean sendKeyEvent(KeyEvent event) {
                return handleKey(event);
            }
        };
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (handleKey(event)) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (handleKey(event)) return true;
        return super.onKeyUp(keyCode, event);
    }

    private boolean handleKey(KeyEvent event) {
        VncClient c = client;
        if (c == null) return false;
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false;
        }
        int ks = keyCodeToKeysym(code, event);
        if (ks == 0) return false;
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (event.getAction() == KeyEvent.ACTION_DOWN || event.getAction() == KeyEvent.ACTION_UP) {
            c.sendKey(ks, down);
            return true;
        }
        return false;
    }

    static int unicodeToKeysym(int ch) {
        if (ch == '\n' || ch == '\r') return 0xFF0D;
        if (ch == '\t') return 0xFF09;
        if (ch >= 0x20 && ch <= 0x7E) return ch;
        if (ch >= 0xA0 && ch <= 0xFF) return ch;
        if (ch > 0xFF) return 0x01000000 | ch;
        return 0;
    }

    static int keyCodeToKeysym(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DEL: return 0xFF08;
            case KeyEvent.KEYCODE_TAB: return 0xFF09;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return 0xFF0D;
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_BACK: return 0xFF1B;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0xFF51;
            case KeyEvent.KEYCODE_DPAD_UP: return 0xFF52;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0xFF53;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0xFF54;
            case KeyEvent.KEYCODE_PAGE_UP: return 0xFF55;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 0xFF56;
            case KeyEvent.KEYCODE_MOVE_HOME: return 0xFF50;
            case KeyEvent.KEYCODE_MOVE_END: return 0xFF57;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 0xFFFF;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return 0xFFE1;
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return 0xFFE2;
            case KeyEvent.KEYCODE_CTRL_LEFT: return 0xFFE3;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return 0xFFE4;
            case KeyEvent.KEYCODE_ALT_LEFT: return 0xFFE9;
            case KeyEvent.KEYCODE_ALT_RIGHT: return 0xFFEA;
            case KeyEvent.KEYCODE_META_LEFT: return 0xFFEB;
            case KeyEvent.KEYCODE_META_RIGHT: return 0xFFEC;
            default:
                int u = event.getUnicodeChar();
                return u != 0 ? unicodeToKeysym(u) : 0;
        }
    }
}
