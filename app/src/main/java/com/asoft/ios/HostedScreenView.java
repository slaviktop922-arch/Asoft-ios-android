package com.asoft.ios;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen view of iOS 27: shows its frames (HostedScreen) and sends the touches as evdev multi-touch events
 * (HostedTouch, HostedInputLink), in the frame's pixels. The view is the whole frame: its aspect is the frame's on the
 * S25 Ultra (1440 x 3120), so a view position maps to a frame position by scaling alone.
 */
final class HostedScreenView extends SurfaceView implements SurfaceHolder.Callback {
    private static final int DEFAULT_W = 1440, DEFAULT_H = 3120;

    private final String sessionDir;
    private final HostedScreen screen;
    private final HostedInputLink input;
    private final HostedTouch touch;
    private final HostedHardware hardware;
    private boolean touchLocked;
    /** Told when the last finger left the picture (the on-screen keyboard's latched modifiers end with the click). */
    private Runnable lifted;
    /** The mouse's right button is down: its events are not touches (HostedHardware made the right click). */
    private boolean secondaryDown;
    /** View pixels from the picture's top and bottom in which a finger coming down is put on the edge (HostedTouch.mapDown); 0: nowhere. */
    private final float rimBand;

    HostedScreenView(Context context, File sessionFolder, boolean mac, boolean rim) {
        this(context, sessionFolder, mac, rim, false);
    }

    /** @overOther: the frames keep their alpha and lie over another surface of this window (VisionCameraView). */
    HostedScreenView(Context context, File sessionFolder, boolean mac, boolean rim, boolean overOther) {
        super(context);
        rimBand = rim ? HostedTouch.RIM_MM * context.getResources().getDisplayMetrics().ydpi / 25.4f : 0f;
        sessionDir = sessionFolder.getPath();
        screen = new HostedScreen(new File(sessionFolder, "display.sock").getPath(), overOther);
        input = new HostedInputLink(new File(sessionFolder, "input.sock").getPath());
        touch = new HostedTouch(input);
        hardware = new HostedHardware(touch, (step, delay) -> postDelayed(step, delay), mac);
        setFocusable(false);
        // no alpha in the layer: the guest's X byte is not an opacity, unless it was told to keep it one
        getHolder().setFormat(overOther ? PixelFormat.TRANSLUCENT : PixelFormat.RGBX_8888);
        if (overOther) {
            setZOrderMediaOverlay(true);
        }
        getHolder().addCallback(this);
    }

    String sessionDir() {
        return sessionDir;
    }

    /** The frame's size from xnuhost's hello (1440 x 3120 until there is one). */
    int frameWidth() {
        return screen.frameWidth();
    }

    int frameHeight() {
        return screen.frameHeight();
    }

    /** A small copy of the picture as it is seen now, @width x @height (HostedScreen.snapshot), or null. Any thread. */
    int[] snapshot(int width, int height) {
        int turn = screen.turn(), w = DuoTurn.shownW(turn, width, height), h = DuoTurn.shownH(turn, width, height);
        return DuoTurn.pixels(turn, screen.snapshot(w, h), w, h);
    }

    /** The Duo's link (HostedInputLink.listen): told of the lit panel, and it turns the inner one's frames. Before the view is shown. */
    void duo(HostedInputLink.Panels told, HostedScreen.Turner turner) {
        screen.setTurner(turner);
        input.listen(told);
    }

    /** The hinge's angle in hundredths of a degree (DuoLink.fold). */
    void fold(int centidegrees) {
        input.fold(centidegrees);
    }

    /** The picture's connection is open. */
    boolean connected() {
        return screen.connected();
    }

    /** The picture's connection has shown at least one frame. */
    boolean showsFrame() {
        return screen.showsFrame();
    }

    /** Native display counters: frames posted, lock time, copy time and copied pixels. */
    long[] displayStats() {
        return screen.stats();
    }

    /** Ends the display thread and the input thread; the view is not used afterwards. */
    void release() {
        getHolder().removeCallback(this);
        screen.stop();
        input.close();
    }

    // The side edges' middle bands go to the guest (iOS's own edge swipes, e.g. back in Settings) instead of
    // Android's back gesture; Android grants at most 200 dp of height per edge.
    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (!changed) {
            return;
        }
        float dp = getResources().getDisplayMetrics().density;
        int w = r - l, h = b - t, band = (int) (199 * dp), edge = (int) (48 * dp), top = Math.max(0, (h - band) / 2);
        List<Rect> rects = new ArrayList<>();
        rects.add(new Rect(0, top, Math.min(edge, w), Math.min(h, top + band)));
        rects.add(new Rect(Math.max(0, w - edge), top, w, Math.min(h, top + band)));
        setSystemGestureExclusionRects(rects);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        SurfaceControl control = null;
        try {
            control = getSurfaceControl();
        } catch (RuntimeException e) {
            // the native side makes the layer from the Surface
        }
        screen.start(holder.getSurface(), control);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        screen.setViewSize(width, height);
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        screen.stop();
    }

    // ---- touch ----------------------------------------------------------------------------------------------------

    // The frame's pixel under a view position. The picture may be shown turned (HostedScreen.turn): the position is first a pixel
    // of what is seen, then the frame's.
    private int mapX(float x, float y) {
        final int[] at = pictureAt();
        return DuoTurn.frameX(screen.turn(), HostedTouch.map(x - at[0], shownWidth(), at[2]), HostedTouch.map(y - at[1], shownHeight(), at[3]),
                pictureWidth(), pictureHeight());
    }

    private int mapY(float x, float y) {
        final int[] at = pictureAt();
        return DuoTurn.frameY(screen.turn(), HostedTouch.map(x - at[0], shownWidth(), at[2]), HostedTouch.map(y - at[1], shownHeight(), at[3]),
                pictureWidth(), pictureHeight());
    }

    // A finger coming down: on the picture's top or bottom edge when it lands within the band of it.
    private void down(int id, float x, float y) {
        final int[] at = pictureAt();
        int sx = HostedTouch.map(x - at[0], shownWidth(), at[2]), sy = HostedTouch.mapDown(y - at[1], shownHeight(), at[3], rimBand);
        touch.down(id, DuoTurn.frameX(screen.turn(), sx, sy, pictureWidth(), pictureHeight()),
                DuoTurn.frameY(screen.turn(), sx, sy, pictureWidth(), pictureHeight()));
    }

    /** The picture's size as it is seen: the frame's, turned. */
    int shownWidth() {
        return DuoTurn.shownW(screen.turn(), pictureWidth(), pictureHeight());
    }

    int shownHeight() {
        return DuoTurn.shownH(screen.turn(), pictureWidth(), pictureHeight());
    }

    /** Where the picture is in the view: {x, y, width, height}. */
    int[] pictureAt() {
        return screen.fitted() ? HostedTouch.fit(shownWidth(), shownHeight(), getWidth(), getHeight())
                : new int[] {0, 0, getWidth(), getHeight()};
    }

    /**
     * The guest drives the pointer device (or no longer): a mouse then moves the guest's own cursor, so Android's is
     * hidden over the picture.
     */
    void setPointerReady(boolean ready) {
        if (ready != hardware.pointer()) {
            hardware.setPointer(ready);
            setPointerIcon(ready ? PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_NULL) : null);
        }
    }

    // The mouse as a pointer: its position, buttons and wheel steps (HostedHardware.point).
    private void point(MotionEvent e, int buttons) {
        hardware.point(mapX(e.getX(), e.getY()), mapY(e.getX(), e.getY()), buttons, e.getActionMasked() == MotionEvent.ACTION_SCROLL
                ? e.getAxisValue(MotionEvent.AXIS_VSCROLL) : 0);
    }

    private static int buttons(MotionEvent e) {
        int s = e.getButtonState();
        return ((s & MotionEvent.BUTTON_PRIMARY) != 0 ? 1 : 0) | ((s & MotionEvent.BUTTON_SECONDARY) != 0 ? 2 : 0)
                | ((s & MotionEvent.BUTTON_TERTIARY) != 0 ? 4 : 0);
    }

    // A mouse's wheel and right button at the frame position under it (HostedHardware).
    private void wheel(MotionEvent e) {
        hardware.scroll(mapX(e.getX(), e.getY()), mapY(e.getX(), e.getY()), e.getAxisValue(MotionEvent.AXIS_VSCROLL), pictureWidth(),
                pictureHeight());
    }

    /**
     * This screen shows visionOS: no pointer device, so a mouse's click is a touch and its wheel a short drag (ScrollDrag),
     * and a controller's pointer is the app's drawing (HostedPad). Taps are held (HostedTouch.holdTaps).
     */
    void vision() {
        hardware.vision();
        // a tap too short for visionOS is held long enough, whoever makes it (finger, controller, goggles, mouse)
        touch.holdTaps((step, delay) -> postDelayed(step, delay), android.os.SystemClock::uptimeMillis);
    }

    private int pictureWidth() {
        return screen.frameWidth() > 0 ? screen.frameWidth() : DEFAULT_W;
    }

    private int pictureHeight() {
        return screen.frameHeight() > 0 ? screen.frameHeight() : DEFAULT_H;
    }

    @Override
    public boolean onHoverEvent(MotionEvent e) {
        if (hardware.pointer() && e.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (!touchLocked) {
                point(e, buttons(e));
            }
            return true;
        }
        return super.onHoverEvent(e);
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent e) {
        if (hardware.pointer() && e.isFromSource(InputDevice.SOURCE_MOUSE)) {
            int action = e.getActionMasked();
            if (!touchLocked && (action == MotionEvent.ACTION_SCROLL || action == MotionEvent.ACTION_BUTTON_PRESS
                    || action == MotionEvent.ACTION_BUTTON_RELEASE)) {
                point(e, buttons(e));
            }
            return true;
        }
        if (e.isFromSource(InputDevice.SOURCE_MOUSE) && e.getActionMasked() == MotionEvent.ACTION_SCROLL) {
            if (!touchLocked) {
                wheel(e);
            }
            return true;
        }
        return super.onGenericMotionEvent(e);
    }

    /** True when @e belongs to a right click: from the right button going down to the end of that press. */
    private boolean secondary(MotionEvent e) {
        int action = e.getActionMasked();
        if (!secondaryDown) {
            if (action != MotionEvent.ACTION_DOWN || e.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE
                    || (e.getButtonState() & MotionEvent.BUTTON_SECONDARY) == 0) {
                return false;
            }
            secondaryDown = true;
            hardware.rightClick(mapX(e.getX(), e.getY()), mapY(e.getX(), e.getY()), pictureWidth(), pictureHeight());
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            secondaryDown = false;
        }
        return true;
    }

    // Fingers given in the frame's own pixels: the Duo's book (DuoCase), where the picture is drawn in perspective.

    /** MotionEvent.ACTION_DOWN, _MOVE or _UP of the finger @id; a move is sent with the next frameEnd. */
    void frameTouch(int action, int id, int x, int y) {
        if (touchLocked) {
            return;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            touch.down(id, x, y);
        } else if (action == MotionEvent.ACTION_MOVE) {
            touch.move(id, x, y);
        } else {
            touch.up(id);
        }
    }

    void frameEnd() {
        if (!touchLocked) {
            touch.endFrame();
        }
    }

    /** Every finger the guest holds is lifted. */
    void cancelTouches() {
        touch.cancelAll();
    }

    void onLift(Runnable r) {
        lifted = r;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        boolean taken = touched(e);
        if (lifted != null && !touchLocked && e.getActionMasked() == MotionEvent.ACTION_UP) {
            lifted.run();               // after the last finger's frame: a latched Command is still down for it
        }
        return taken;
    }

    private boolean touched(MotionEvent e) {
        if (touchLocked) {
            return true;
        }
        if (hardware.pointer() && e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
            int action = e.getActionMasked(), held = buttons(e);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                held = 0;
            } else if (held == 0) {
                held = 1;       // a press that names no button (some pads): the left one
            }
            point(e, held);
            return true;
        }
        if (secondary(e)) {
            return true;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = e.getActionIndex();
                down(e.getPointerId(idx), e.getX(idx), e.getY(idx));
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                // the batched history goes out as frames of its own, oldest first, then the current positions
                int n = e.getHistorySize();
                for (int h = 0; h <= n; h++) {
                    for (int i = 0; i < e.getPointerCount(); i++) {
                        float fx = h < n ? e.getHistoricalX(i, h) : e.getX(i);
                        float fy = h < n ? e.getHistoricalY(i, h) : e.getY(i);
                        touch.move(e.getPointerId(i), mapX(fx, fy), mapY(fx, fy));
                    }
                    touch.endFrame();
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                touch.up(e.getPointerId(e.getActionIndex()));
                break;
            case MotionEvent.ACTION_CANCEL:
                touch.cancelAll();
                break;
            default:
                break;
        }
        return true;
    }

    /** A key (KEY_VOLUMEDOWN / KEY_VOLUMEUP / KEY_HOMEPAGE / KEY_POWER): press or release, each its own frame. */
    void sendKey(int code, boolean press) {
        touch.key(code, press);
    }

    /** HostedScreen.covered. */
    int covered() {
        return screen.covered();
    }

    /** visionOS's kernel has the crown's own device: the drawn crown turns it. */
    void setCrownDevice(boolean there) {
        hardware.setCrownDevice(there);
    }

    /** The Digital Crown turned by @units of the wheel: false when the guest takes none (nothing sent). */
    boolean crown(int units) {
        return hardware.crown(units);
    }

    /** visionOS's head pose in 16.16 fixed point (HostedHeadSensor); any thread. */
    void headPose(int w, int x, int y, int z) {
        input.postPose(w, x, y, z);
    }

    /** Where the head's poses go, with a position or without (HostedHeadSensor). */
    HostedHeadSensor.Sink headSink() {
        return new HostedHeadSensor.Sink() {
            @Override
            public void pose(int w, int x, int y, int z) {
                headPose(w, x, y, z);
            }

            @Override
            public void pose(int w, int x, int y, int z, int px, int py, int pz) {
                input.postPose(w, x, y, z, px, py, pz);
            }
        };
    }

    /** The goggles' click: a finger on the middle of the picture, down or up, whatever the touch lock says. */
    void click(boolean down) {
        if (down) {
            int[] at = HostedLens.click(pictureWidth(), pictureHeight());
            touch.down(0, at[0], at[1]);
        } else {
            touch.up(0);
        }
    }

    /** The goggles' drag: a finger (MotionEvent's action) at @u across and @v down, 0 to 1, of the picture, whatever the touch lock says. */
    void drag(int action, double u, double v) {
        int x = (int) Math.round(u * (pictureWidth() - 1)), y = (int) Math.round(v * (pictureHeight() - 1));
        if (action == MotionEvent.ACTION_DOWN) {
            touch.down(0, x, y);
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (touch.move(0, x, y)) {
                touch.endFrame();
            }
        } else {
            touch.up(0);
        }
    }

    /** The finger of a controller's pinch: its own slot, apart from real fingers (low), the gestures' two (top). */
    static final int PAD_SLOT = 7;

    /**
     * A controller's pinch (HostedPad), MotionEvent's action at @u across and @v down of the picture, whatever the touch lock
     * says. No second finger beside the goggles' button or a finger on the glass: visionOS would read two hands.
     */
    void pad(int action, double u, double v) {
        int x = (int) Math.round(u * (pictureWidth() - 1)), y = (int) Math.round(v * (pictureHeight() - 1));
        if (action == MotionEvent.ACTION_DOWN) {
            hardware.finishScroll();
            if (!touch.isDown(0) && !touch.press(PAD_SLOT, x, y)) {
                touch.down(PAD_SLOT, x, y);
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (touch.move(PAD_SLOT, x, y)) {
                touch.endFrame();
            }
        } else if (hoverOn && hoverShown) {
            touch.release(PAD_SLOT);
        } else {
            touch.up(PAD_SLOT);
        }
    }

    // ---- visionOS's pointer that follows the app's (a kernel with asoft-hid-hover) --------------------------------

    private boolean hoverOn, hoverShown, hoverWanted;
    private double hoverU, hoverV;

    /** The kernel takes a hovering contact and the setting asks for one. */
    void setHover(boolean on) {
        if (on != hoverOn) {
            hoverOn = on;
            hoverChanged();
        }
    }

    /** The app's pointer is at (@u, @v) of the picture, drawn (@shown) or not: a contact hovers there, or none. */
    void hoverAt(double u, double v, boolean shown) {
        hoverU = u;
        hoverV = v;
        hoverShown = shown;
        hoverChanged();
    }

    // goes at once; comes and moves at the display's rate, the newest place
    private void hoverChanged() {
        if (!hoverOn || !hoverShown) {
            if (touch.isHovering(PAD_SLOT)) {
                touch.up(PAD_SLOT);
            }
        } else if (!hoverWanted) {
            hoverWanted = true;
            postOnAnimation(() -> {
                hoverWanted = false;
                // not beside the wheel's finger: two contacts would be two hands
                if (hoverOn && hoverShown && !hardware.dragging()) {
                    touch.hover(PAD_SLOT, (int) Math.round(hoverU * (pictureWidth() - 1)),
                            (int) Math.round(hoverV * (pictureHeight() - 1)));
                }
            });
        }
    }

    /** A captured mouse's wheel at (@u, @v), @notches positive towards the top: a short drag (a finger moves down to go up). */
    void scrollAt(double u, double v, double notches) {
        hardware.dragScroll((int) Math.round(u * (pictureWidth() - 1)), (int) Math.round(v * (pictureHeight() - 1)), 0,
                notches * pictureHeight() / (double) HostedHardware.IOS_DRAG_PART, pictureWidth(), pictureHeight());
    }

    /** Whether the goggles' button or a finger holds the guest's first slot. */
    boolean fingerDown() {
        return touch.isDown(0);
    }

    /** Where the picture is in this view: {x, y, width, height}. */
    int[] pictureRect() {
        return pictureAt();
    }

    /** A connection to the guest's display is open. */
    boolean picture() {
        return screen.connected();
    }

    /** The frames come in the app's own buffers (HostedScreen.fitted), which is what the goggles draw from. */
    boolean ownBuffers() {
        return screen.fitted();
    }

    /** A hardware keyboard's key by its Linux key code (HostedHardware.key): true when it is the guest's. */
    boolean hardwareKey(int scanCode, boolean press, int repeat) {
        return hardware.key(scanCode, press, repeat);
    }

    /** Releases the hardware keys the guest still holds. */
    void releaseKeys() {
        hardware.releaseKeys();
    }

    /** The bar's touch lock: touches on the picture stay away from iOS (the fingers down are lifted). */
    void setTouchLocked(boolean locked) {
        touchLocked = locked;
        if (locked) {
            hardware.finishScroll();
            touch.cancelAll();
        }
    }

    boolean touchLocked() {
        return touchLocked;
    }

    // Points of what is seen as the frame's.
    private int[][] turned(int[][] p) {
        for (int[] at : p) {
            int x = at[0], y = at[1];
            at[0] = DuoTurn.frameX(screen.turn(), x, y, pictureWidth(), pictureHeight());
            at[1] = DuoTurn.frameY(screen.turn(), x, y, pictureWidth(), pictureHeight());
        }
        return p;
    }

    /** iOS's Home: the swipe up from the bottom edge (HostedGesture), by the first finger slot that is free. */
    void swipeHome() {
        int free = 0;
        while (free < HostedTouch.SLOTS - 1 && touch.isDown(free)) {
            free++;
        }
        final int slot = free;
        final int[][] points = turned(HostedGesture.homeSwipe(shownWidth(), shownHeight()));
        for (int i = 0; i < points.length; i++) {
            final int step = i;
            postDelayed(() -> {
                if (step == 0) {
                    touch.down(slot, points[0][0], points[0][1]);
                } else {
                    touch.move(slot, points[step][0], points[step][1]);
                    touch.endFrame();
                }
                if (step == points.length - 1) {
                    touch.up(slot);
                }
            }, step * HostedGesture.STEP_MS);
        }
    }

    /** A short tap where HostedGesture.wakeTap says (a sleeping iOS 16 display wakes on a touch), by the first finger slot that is free. */
    void wakeTap() {
        int free = 0;
        while (free < HostedTouch.SLOTS - 1 && touch.isDown(free)) {
            free++;
        }
        final int slot = free;
        final int[] at = turned(new int[][] {HostedGesture.wakeTap(shownWidth(), shownHeight())})[0];
        touch.down(slot, at[0], at[1]);
        postDelayed(() -> touch.up(slot), HostedGesture.WAKE_TAP_MS);
    }
}
