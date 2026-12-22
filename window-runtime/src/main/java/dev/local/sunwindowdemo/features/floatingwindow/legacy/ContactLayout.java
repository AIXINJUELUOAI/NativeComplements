package dev.local.sunwindowdemo;

/** Reserve room for the companion in display coordinates. */
final class ContactLayout {
    static final int SPACE_DP=80;
    static final int ROW_DP=64,PORTRAIT_GAP_DP=10,SIDE_GAP_DP=10;
    private static final int PORTRAIT_HANDLE_GAP_DP=12;
    static final int ENTRY_WAIT_MS=120;
    static int portraitCellWidth(int available,int count,int minWidth){
        return Math.max(1,Math.min(available/count,Math.max(minWidth,available/4)));
    }
    static Geometry.Placement window(Geometry.Placement base,float space,float progress,float safeBottom,float density){
        if(base==null||!Float.isFinite(space)||!Float.isFinite(progress)||!Float.isFinite(safeBottom)
            ||!Float.isFinite(density)||space<0||density<=0)throw new IllegalArgumentException("contact layout");
        if(progress<=0||space==0)return base;
        MotionStyle.Bar bar=MotionStyle.bar(base.scale());
        // Keep the existing reservation unless the handle would extend past it at a small normal scale.
        float reveal=Math.min(1,progress);
        float offset=Math.max(space*reveal,portraitHandleOffset(reveal,base.scale(),density));
        int thickness=Math.max(1,Math.round(bar.thickness()*density));
        float height=base.height()*base.scale()+bar.margin()*density+offset;
        float available=Math.max(1,safeBottom-base.y()-thickness);
        if(height<=available)return base;
        float scale=base.scale()*(available/height);
        return new Geometry.Placement(base.width(),base.height(),scale,
            base.x()+base.width()*(base.scale()-scale)/2,base.y());
    }
    // Choose from the unadjusted normal pose so fitting and live resize cannot flip the controls.
    static boolean handleOnLeft(Geometry.Placement base,float left,float right){
        return base.x()-left>right-base.x()-base.width()*base.scale();
    }
    static Geometry.Placement sideWindow(Geometry.Placement base,float progress,float left,float right,float density,boolean handleLeft){
        if(base==null||!Float.isFinite(progress)||!Float.isFinite(left)||!Float.isFinite(right)
            ||!Float.isFinite(density)||right<=left||density<=0)throw new IllegalArgumentException("side contact layout");
        if(progress<=0)return base;
        float reveal=Math.min(1,progress);
        MotionStyle.Bar bar=MotionStyle.bar(base.scale());
        float contacts=(Math.round(ROW_DP*density)+SIDE_GAP_DP*density)*reveal;
        float handle=bar.margin()*density+sideHandleOffset(reveal,base.scale(),density);
        // Keep one pixel for the handle even if the entire group is scaled down.
        int thickness=Math.max(1,Math.round(bar.thickness()*density));
        float available=Math.max(1,right-left-thickness);
        float width=base.width()*base.scale();
        float ratio=Math.min(1,available/(width+contacts+handle));
        float minX=left+(handleLeft?handle*ratio+thickness:contacts*ratio);
        float maxX=right-width*ratio-(handleLeft?contacts*ratio:handle*ratio+thickness);
        float x=Math.max(minX,Math.min(base.x(),maxX));
        if(x==base.x()&&ratio==1)return base;
        float scale=base.scale()*ratio;
        return new Geometry.Placement(base.width(),base.height(),scale,x,
            base.y()+base.height()*(base.scale()-scale)/2);
    }
    static float sideHandleOffset(float progress,float normalScale,float density){
        return (SIDE_GAP_DP-MotionStyle.bar(normalScale).margin())*density*progress;
    }
    static float portraitHandleOffset(float progress,float normalScale,float density){
        // The handle renderer already adds its normal margin.
        return (Math.round(ROW_DP*density)+(PORTRAIT_GAP_DP+PORTRAIT_HANDLE_GAP_DP-MotionStyle.bar(normalScale).margin())*density)*progress;
    }
    static float handleOffset(float space,float referenceScale,float scale){
        return referenceScale<=0?0:space*scale/referenceScale;
    }
}
