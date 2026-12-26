package com.prashantroy.musehands;

/**
 * Tap-vs-drag and position math for the floating "Stop Muse"
 * pill (v0.4.1). Pure and JVM-testable; LeaseService owns the
 * MotionEvents, the WindowManager and persistence (State).
 *
 * The pill is a safety control, so the decision rule is strict:
 * a press becomes a drag ONLY once the finger has moved beyond
 * the touch slop. Any press that never became a drag is a tap
 * and must fire Stop, however long it was held; a drag must
 * never fire Stop. There is deliberately no time component:
 * adding a tap timeout would let a slow deliberate press fall
 * between drag and tap and be swallowed, which is the one
 * outcome this control must never produce.
 *
 * Coordinates are WindowManager.LayoutParams x/y under the
 * pill's Gravity.TOP|Gravity.END anchoring, unchanged from
 * earlier versions: x is the offset inward from the end (right)
 * edge, so dragging the finger right (positive finger dx)
 * DECREASES x, and dragging down (positive finger dy)
 * increases y. Under this anchoring both axes clamp to
 * [0, displaySize - viewSize].
 */
public final class OverlayDragPolicy {
    private OverlayDragPolicy(){}
    /** LayoutParams x/y when no position has ever been stored. */
    public static final int DEFAULT_X=24;
    public static final int DEFAULT_Y=120;

    /**
     * True once total finger movement from the down point
     * exceeds the touch slop (Euclidean, strictly greater, so a
     * press sitting exactly at the slop is still a tap).
     */
    public static boolean movedBeyondSlop(float dx,float dy,
                                          int slopPx){
        if(slopPx<0) slopPx=0;
        double d2=(double)dx*dx+(double)dy*dy;
        return d2>(double)slopPx*slopPx;
    }

    /** A press is a tap iff it never became a drag. */
    public static boolean isTap(float dx,float dy,int slopPx){
        return !movedBeyondSlop(dx,dy,slopPx);
    }

    /** New LayoutParams x after dragging by finger dx (END gravity). */
    public static int draggedX(int startX,float fingerDx){
        return Math.round(startX-fingerDx);
    }

    /** New LayoutParams y after dragging by finger dy (TOP gravity). */
    public static int draggedY(int startY,float fingerDy){
        return Math.round(startY+fingerDy);
    }

    /** Largest legal LayoutParams value on one axis. */
    public static int maxOffset(int displaySize,int viewSize){
        return Math.max(0,displaySize-viewSize);
    }

    /** Clamp a LayoutParams value into [0, maxOffset]. */
    public static int clamp(int value,int displaySize,int viewSize){
        int max=maxOffset(displaySize,viewSize);
        return value<0?0:(value>max?max:value);
    }
}
