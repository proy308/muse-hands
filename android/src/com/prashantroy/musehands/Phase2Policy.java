package com.prashantroy.musehands;

import java.util.*;

/** Pure Phase 2 logic: screenshot sizing/caps, coordinate mapping,
 *  approval requirement and app-manager filtering. JVM-testable. */
public final class Phase2Policy {
    private Phase2Policy(){}

    public static final int SCREENSHOT_MAX_WIDTH=1080;
    public static final int SCREENSHOT_JPEG_QUALITY=80;
    /** Cap on base64 payload length in the JSON response. */
    public static final int SCREENSHOT_MAX_BASE64=1400000;
    /** Coordinate actions must bind to a screenshot this fresh. */
    public static final long SCREENSHOT_SNAPSHOT_TTL_MS=30000L;
    /** 120ms: 80ms single-point taps completed in callback but were
     *  ignored by Tesco and LinkedIn on physical S22 (v0.3.2). */
    public static final int TAP_DURATION_MS=120;
    public static final int TAP_MIN_DURATION_MS=100;
    /** A stationary touch held ~300ms is not a reliable tap in
     *  canvas/React Native apps; tap_at is clamped to a real tap. */
    public static final int TAP_MAX_DURATION_MS=180;
    /** Micro-move inside touch slop so stroke emits move events. */
    public static final int TAP_MICRO_MOVE_PX=2;
    public static final int LONG_PRESS_DEFAULT_MS=600;
    /** Frames to wait after fully removing Stop overlay before an
     *  injected gesture: one for detach/layout, one for the target
     *  window to be presented without any overlay window (v0.3.4). */
    public static final int OVERLAY_REMOVAL_FRAME_WAITS=2;
    /** Bound on the frame wait so a sleeping display cannot stall a
     *  gesture indefinitely; removal itself is synchronous. */
    public static final long OVERLAY_REMOVAL_WAIT_TIMEOUT_MS=750L;

    /** Restore floating Stop after a gesture only while the
     *  connection is still live. Stop/revoke during the gesture
     *  must never resurrect the overlay; a connection restarted
     *  during the gesture should get its Stop back. */
    public static boolean shouldRestoreOverlayAfterGesture(
            boolean accepting,boolean connectionLive,
            boolean canDrawOverlays){
        return accepting&&connectionLive&&canDrawOverlays;
    }

    public static int effectiveGestureDuration(String action,
                                               int requestedMs){
        if("long_press_at".equals(action))
            return Math.max(400,Math.min(2000,requestedMs));
        return Math.max(TAP_MIN_DURATION_MS,
            Math.min(TAP_MAX_DURATION_MS,requestedMs));
    }

    /** Screenshot-image pixel to real-display pixel, edge-aligned. */
    public static int[] mapScreenshotPixel(int x,int y,int snapWidth,
            int snapHeight,int dispWidth,int dispHeight){
        if(!pixelInBounds(x,y,snapWidth,snapHeight)
                ||dispWidth<=0||dispHeight<=0) return null;
        int px=snapWidth<=1?0:(int)Math.round(
            (double)x*(dispWidth-1)/(snapWidth-1));
        int py=snapHeight<=1?0:(int)Math.round(
            (double)y*(dispHeight-1)/(snapHeight-1));
        return new int[]{px,py};
    }

    /**
     * Stroke points for a coordinate tap/long-press: start, 2px
     * micro-move toward display interior, back to start. A
     * zero-length single-point Path completed in the gesture
     * callback but produced no visible effect in Tesco or LinkedIn
     * on the physical S22 (v0.3.2, callback completed, screenshot
     * unchanged); a short multi-point stroke emits down/move/up
     * like a human tap while staying far inside touch slop, so it
     * cannot become a scroll or cancel a long press.
     */
    public static int[][] tapStrokePoints(int px,int py,
            int dispWidth,int dispHeight){
        int mx=px+(px+TAP_MICRO_MOVE_PX<dispWidth
            ?TAP_MICRO_MOVE_PX:-TAP_MICRO_MOVE_PX);
        int my=py+(py+TAP_MICRO_MOVE_PX<dispHeight
            ?TAP_MICRO_MOVE_PX:-TAP_MICRO_MOVE_PX);
        mx=Math.max(0,Math.min(Math.max(0,dispWidth-1),mx));
        my=Math.max(0,Math.min(Math.max(0,dispHeight-1),my));
        return new int[][]{{px,py},{mx,my},{px,py}};
    }

    public static String gestureOutcome(boolean dispatched,
                                        String callback){
        if(!dispatched) return "dispatch_rejected";
        if("completed".equals(callback)) return "completed";
        if("cancelled".equals(callback)) return "cancelled";
        return "callback_timeout";
    }

    /** Scale to max width, preserving aspect; never upscale. */
    public static int[] scaledDimensions(int width,int height,int maxWidth){
        if(width<=0||height<=0) return new int[]{0,0};
        if(width<=maxWidth) return new int[]{width,height};
        int h=Math.max(1,(int)Math.round((double)height*maxWidth/width));
        return new int[]{maxWidth,h};
    }

    public static boolean screenshotResponseFits(int base64Length){
        return base64Length>0&&base64Length<=SCREENSHOT_MAX_BASE64;
    }

    /** Normalised 0..1000 to pixel in a width x height screenshot. */
    public static int[] normalizedToPixel(int nx,int ny,int width,int height){
        if(nx<0||nx>1000||ny<0||ny>1000||width<=0||height<=0) return null;
        int px=(int)Math.round(nx*(width-1)/1000.0);
        int py=(int)Math.round(ny*(height-1)/1000.0);
        return new int[]{px,py};
    }

    public static boolean pixelInBounds(int x,int y,int width,int height){
        return x>=0&&y>=0&&x<width&&y<height;
    }

    /**
     * Coordinate tap approval: required when the caller labels the
     * action consequential, or when the caller-supplied label itself
     * matches the consequential verb list. The label is Muse's honest
     * description of what is at those coordinates; phone cannot verify
     * it against a canvas app, so chat approval remains the gate.
     */
    public static boolean requiresApproval(String label,
                                           boolean consequentialFlag){
        if(consequentialFlag) return true;
        return label!=null&&Consequential.isConsequential(label,"");
    }

    /**
     * Screenshot snapshot still matches display orientation/aspect.
     * Rotation between screenshot and coordinate tap makes the
     * snapshot stale even inside its TTL.
     */
    public static boolean orientationMatches(int snapWidth,int snapHeight,
                                             int dispWidth,int dispHeight){
        if(snapWidth<=0||snapHeight<=0||dispWidth<=0||dispHeight<=0)
            return false;
        if((snapWidth>snapHeight)!=(dispWidth>dispHeight)) return false;
        if((snapWidth==snapHeight)!=(dispWidth==dispHeight)) return false;
        double snapAspect=(double)snapWidth/snapHeight;
        double dispAspect=(double)dispWidth/dispHeight;
        return Math.abs(snapAspect-dispAspect)/dispAspect<=0.02;
    }

    public static boolean screenshotSnapshotFresh(long takenAtMs,long nowMs){
        return takenAtMs>0&&nowMs>=takenAtMs
            &&nowMs-takenAtMs<=SCREENSHOT_SNAPSHOT_TTL_MS;
    }

    // ---- App manager logic ----
    public static final class AppEntry {
        public final String label,pkg;
        public final boolean whitelisted,blocked,seed;
        public AppEntry(String label,String pkg,boolean whitelisted,
                        boolean blocked,boolean seed){
            this.label=label==null?"":label;
            this.pkg=pkg==null?"":pkg;
            this.whitelisted=whitelisted;
            this.blocked=blocked;
            this.seed=seed;
        }
    }

    public static boolean appMatches(AppEntry e,String query){
        if(query==null||query.trim().isEmpty()) return true;
        String q=query.trim().toLowerCase(Locale.ROOT);
        return e.label.toLowerCase(Locale.ROOT).contains(q)
            ||e.pkg.toLowerCase(Locale.ROOT).contains(q);
    }

    /** Whitelisted first, then label A-Z; hard-blocked last. */
    public static List<AppEntry> filterAndSort(List<AppEntry> apps,
                                               String query){
        List<AppEntry> out=new ArrayList<>();
        for(AppEntry e:apps) if(appMatches(e,query)) out.add(e);
        out.sort((a,b)->{
            if(a.whitelisted!=b.whitelisted) return a.whitelisted?-1:1;
            if(a.blocked!=b.blocked) return a.blocked?1:-1;
            int c=a.label.compareToIgnoreCase(b.label);
            return c!=0?c:a.pkg.compareToIgnoreCase(b.pkg);
        });
        return out;
    }
}
