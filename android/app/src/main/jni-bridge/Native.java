package dev.nxnative.android;

import android.view.Surface;

/**
 * Bridge to libnxlaunch.so / libnxhost.so (the RupeeX native host).
 * Internal link class only; not visible in the user interface.
 * Symbols: Java_dev_nxnative_android_Native_* in nxlaunch.c.
 */
public final class Native {
    private Native() {}

    /** Loads the generic host libraries. Throws UnsatisfiedLinkError on failure. */
    public static synchronized void load() {
        System.loadLibrary("nxhost");
        System.loadLibrary("nxlaunch");
    }

    /** Starts the host (nxhost_main) on its own thread. args[0] = game/pack dir. */
    public static native int start(String[] args, String[] env, String logPath, String cwd);

    /** Writes a line into the host log. */
    public static native void note(String line);

    /** Gives the host the game Surface (null releases). */
    public static native void setSurface(Surface surface);

    /** True when the host accepts input events. */
    public static native boolean hasInput();

    /** Gamepad key (device id, key code, down). */
    public static native boolean key(int device, int keyCode, boolean down);

    /** Joystick axes (MotionEvent.AXIS_* codes and values). */
    public static native boolean axes(int device, int[] axes, float[] values);

    /** One touch pointer: action (MotionEvent), pointer id, x/y normalized 0..1 of the view. */
    public static native void touch(int action, int pointer, float x, float y);

    /** View size and the game's picture rect in it (normalized). */
    public static native void touchLayout(float viewW, float viewH, float picX, float picY, float picW, float picH);

    /** Enables/disables the host on-screen touch controls. */
    public static native void touchControlsEnable(boolean on);

    /** Declares the launcher layout: 6 floats per control (kind, buttons, stick, x, y, r). */
    public static native int touchControlsSet(float[] controls);

    /** Current control state: pressed bits per control and stick deflection lx,ly,rx,ry. */
    public static native void touchControlsState(long[] pressed, float[] stick);

    /** Lifecycle: 0 onPause, 1 onStop, 2 onStart, 3 onResume. */
    public static native void lifecycle(int event);
}
