package dev.local.sunwindowdemo;
public final class StateChecks {
    static void eq(String expected,String got){if(!expected.equals(got))throw new AssertionError(expected+" != "+got);}
    public static void main(String[] args){
        for(float density:new float[]{1,2,4}){
            eq("normal",GestureMath.horizontalRelease(47*density,48*density));
            eq("full",GestureMath.horizontalRelease(48*density,48*density));
            eq("mini",GestureMath.horizontalRelease(-48*density,48*density));
            eq("normal",GestureMath.horizontalRelease(0,48*density));
        }
        if(Math.abs(GestureMath.horizontalScale(.8f,48,48,1)-.88f)>.0001f)throw new AssertionError("horizontal growth");
        if(Math.abs(GestureMath.horizontalScale(.8f,-48,48,1)-.72f)>.0001f)throw new AssertionError("horizontal shrink");
        if(GestureMath.horizontalScale(.8f,480,48,.81f)>.81001f)throw new AssertionError("safe fit ceiling");
        eq("normal",GestureMath.release(.75f,.75f,false,false));
        eq("mini",GestureMath.release(.59f,.75f,false,false));
        eq("full",GestureMath.release(.87f,.75f,false,false));
        eq("normal",GestureMath.release(.51f,.51f,false,true));
        eq("mini",GestureMath.release(.51f*.65f/.9f,.51f,false,true));
        eq("full",GestureMath.release(.51f*1.01f/.9f,.51f,false,true));
        eq("normal",GestureMath.release(.68f,.68f,true,true));
        eq("mini",GestureMath.release(.59f,.68f,true,true));
        eq("full",GestureMath.release(.87f,.68f,true,true));
        eq("mini",GestureMath.release(.5f*.65f/.9f,.5f,true,false));
        if(Math.abs(GestureMath.dragScale(.75f,-100,1000)-.60f)>.0001f)throw new AssertionError("portrait shrink gain");
        if(Math.abs(GestureMath.dragScale(.75f,100,1000)-.90f)>.0001f)throw new AssertionError("portrait growth gain");
        eq("normal",GestureMath.release(GestureMath.dragScale(.75f,70,1000),.75f,false,false));
        eq("full",GestureMath.release(GestureMath.dragScale(.75f,80,1000),.75f,false,false));
        eq("normal",GestureMath.release(GestureMath.dragScale(.75f,-95,1000),.75f,false,false));
        eq("mini",GestureMath.release(GestureMath.dragScale(.75f,-105,1000),.75f,false,false));
        for(boolean app:new boolean[]{false,true})for(boolean display:new boolean[]{false,true}){
            float normal=app==display?(app?.68f:.75f):.50625f;
            float max=(app==display?.96f:1.1f)*normal/(app==display?(app?.68f:.75f):.9f);
            if(Math.abs(GestureMath.clampScale(.001f,normal,app,display)-.28f)>.0001f)throw new AssertionError("minimum lost");
            if(Math.abs(GestureMath.clampScale(50,normal,app,display)-max)>.0001f)throw new AssertionError("maximum lost");
            eq("mini",GestureMath.release(GestureMath.clampScale(.001f,normal,app,display),normal,app,display));
            eq("full",GestureMath.release(max,normal,app,display));
        }
        if(GestureMath.clampScale(.001f,.2f,false,false)!=.2f)throw new AssertionError("small safe-area fit");
        // A fitted landscape pose can start at .98; the scale clamp must not cap at 1.1.
        for(boolean app:new boolean[]{false,true}){
            Geometry.Placement p=Geometry.place(1200,app,0,0,2670,1200,12);
            float right=GestureMath.clampScale(p.scale()*2,p.scale(),app,true);
            float left=GestureMath.clampScale(0,p.scale(),app,true);
            eq("full",GestureMath.release(right,p.scale(),app,true));
            eq("mini",GestureMath.release(left,p.scale(),app,true));
        }
        boolean rejected=false;try{GestureMath.release(Float.NaN,.75f,false,false);}catch(IllegalArgumentException e){rejected=true;}
        if(!rejected)throw new AssertionError("reject NaN");
        System.out.println("PASS state thresholds: portrait/landscape/reversed orientation, drag directions, invalid scale");
    }
}
