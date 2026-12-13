// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.OverScroller;

/**
 * 120 Hz horizontal workspace pager featuring spring-like deceleration, soft rubber-band
 * overscroll, continuous scroll progress callbacks for wallpaper parallax and progressive blur,
 * and interactive finger-tracked vertical pull-down gestures for Spotlight search.
 */
final class PagedWorkspace extends ViewGroup {
    interface Listener {
        void onPageChanged(int page);
        void onScrollFraction(float pagePosition);
        void onPullProgress(float fraction);
        void onPullRelease(boolean commitOpen);
    }

    private final OverScroller scroller;
    private final int touchSlop;
    private final int minFlingVelocity;
    private final float pullDistancePx;
    private VelocityTracker velocity;
    private Listener listener;

    private int currentPage = 0;
    private float downX, downY, lastX;
    private boolean draggingHorizontal;
    private boolean draggingDown;
    private float lastPullFraction;

    PagedWorkspace(Context c) {
        super(c);
        this.scroller = new OverScroller(c, new DecelerateInterpolator(2.2f));
        ViewConfiguration vc = ViewConfiguration.get(c);
        this.touchSlop = vc.getScaledTouchSlop();
        this.minFlingVelocity = vc.getScaledMinimumFlingVelocity() * 2;
        this.pullDistancePx = GlassTheme.dp(c, 150);
        setClipChildren(false);
    }

    void setListener(Listener l) { this.listener = l; }
    int getCurrentPage() { return currentPage; }
    int getPageCount() { return getChildCount(); }

    void setPage(int page, boolean smooth) {
        int count = getChildCount();
        if (count == 0) return;
        int clamped = Math.max(0, Math.min(page, count - 1));
        int prev = currentPage;
        currentPage = clamped;
        int targetX = clamped * getWidth();
        if (getWidth() > 0) {
            if (!scroller.isFinished()) scroller.abortAnimation();
            if (smooth) {
                int dx = targetX - getScrollX();
                int dur = Math.max(200, Math.min(340, Math.abs(dx) * 320 / Math.max(1, getWidth())));
                scroller.startScroll(getScrollX(), 0, dx, 0, dur);
                postInvalidateOnAnimation();
            } else {
                scrollTo(targetX, 0);
            }
        }
        if (prev != clamped && listener != null) {
            listener.onPageChanged(clamped);
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = MeasureSpec.getSize(heightMeasureSpec);
        int childW = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
        int childH = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).measure(childW, childH);
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l;
        int h = b - t;
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).layout(i * w, 0, (i + 1) * w, h);
        }
        if (currentPage >= getChildCount()) currentPage = Math.max(0, getChildCount() - 1);
        scrollTo(currentPage * w, 0);
    }

    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        if (listener != null && getWidth() > 0) {
            listener.onScrollFraction((float) l / getWidth());
        }
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.getCurrX(), 0);
            postInvalidateOnAnimation();
        }
    }

    private boolean canCurrentPageScrollUp() {
        View child = getChildAt(currentPage);
        return child != null && child.canScrollVertically(-1);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_MOVE && (draggingHorizontal || draggingDown)) return true;
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = ev.getX();
                downY = ev.getY();
                draggingHorizontal = false;
                draggingDown = false;
                lastPullFraction = 0f;
                if (!scroller.isFinished()) scroller.abortAnimation();
                break;
            case MotionEvent.ACTION_MOVE:
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.15f) {
                    draggingHorizontal = true;
                    lastX = ev.getX();
                    if (velocity == null) velocity = VelocityTracker.obtain();
                    velocity.addMovement(ev);
                    return true;
                }
                if (dy > touchSlop * 1.8f && Math.abs(dy) > Math.abs(dx) * 1.5f
                        && !canCurrentPageScrollUp()) {
                    draggingDown = true;
                    if (velocity == null) velocity = VelocityTracker.obtain();
                    velocity.addMovement(ev);
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                draggingHorizontal = false;
                draggingDown = false;
                recycleVelocity();
                break;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(ev);

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = ev.getX();
                downY = ev.getY();
                if (!scroller.isFinished()) scroller.abortAnimation();
                return true;
            case MotionEvent.ACTION_MOVE: {
                float x = ev.getX();
                float y = ev.getY();
                if (!draggingHorizontal && !draggingDown) {
                    float totalX = x - downX;
                    float totalY = y - downY;
                    if (Math.abs(totalX) > touchSlop && Math.abs(totalX) > Math.abs(totalY)) {
                        draggingHorizontal = true;
                    } else if (totalY > touchSlop * 1.8f && Math.abs(totalY) > Math.abs(totalX) * 1.5f
                            && !canCurrentPageScrollUp()) {
                        draggingDown = true;
                    }
                }
                if (draggingDown) {
                    float pull = Math.max(0f, y - downY - touchSlop);
                    lastPullFraction = Math.min(1f, pull / pullDistancePx);
                    if (listener != null) listener.onPullProgress(lastPullFraction);
                    return true;
                }
                if (draggingHorizontal) {
                    float dx = lastX - x;
                    int maxScroll = Math.max(0, (getChildCount() - 1) * getWidth());
                    int next = Math.round(getScrollX() + dx);
                    if (next < 0 || next > maxScroll) next = Math.round(getScrollX() + dx * 0.28f);
                    int over = getWidth() / 4;
                    next = Math.max(-over, Math.min(maxScroll + over, next));
                    scrollTo(next, 0);
                }
                lastX = x;
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (draggingDown) {
                    velocity.computeCurrentVelocity(1000);
                    float vy = velocity.getYVelocity();
                    boolean commit = ev.getActionMasked() == MotionEvent.ACTION_UP
                            && (lastPullFraction >= 0.30f || vy > minFlingVelocity);
                    draggingDown = false;
                    lastPullFraction = 0f;
                    recycleVelocity();
                    if (listener != null) listener.onPullRelease(commit);
                    return true;
                }
                if (draggingHorizontal && getWidth() > 0) {
                    velocity.computeCurrentVelocity(1000);
                    float vx = velocity.getXVelocity();
                    int target = currentPage;
                    if (vx < -minFlingVelocity) target = currentPage + 1;
                    else if (vx > minFlingVelocity) target = currentPage - 1;
                    else target = Math.round((float) getScrollX() / getWidth());
                    setPage(target, true);
                }
                draggingHorizontal = false;
                recycleVelocity();
                return true;
            }
        }
        return super.onTouchEvent(ev);
    }

    private void recycleVelocity() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }
}
