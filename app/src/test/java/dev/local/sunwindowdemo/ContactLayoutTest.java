package dev.local.sunwindowdemo;

import org.junit.Test;
import static org.junit.Assert.*;

public class ContactLayoutTest {
    @Test public void portraitWindowAndContactCellsKeepProportionateSideSpace(){
        var base=Geometry.place(1200,false,0,140,1200,2600,36);
        assertEquals(960,base.width()*base.scale(),.001f);
        assertEquals(240,ContactLayout.portraitCellWidth(960,3,171));
        assertEquals(240,ContactLayout.portraitCellWidth(960,4,171));
        assertEquals(130,ContactLayout.portraitCellWidth(520,4,171));
    }
    @Test public void contactRevealMovesOnlyTheHandleWhenThereIsRoom(){
        for(float normalScale:new float[]{.5f,.8f,.9f}){
            var base=new Geometry.Placement(400,700,normalScale,100,120);
            float density=2.75f,space=Math.round(ContactLayout.SPACE_DP*density);
            float normalMargin=MotionStyle.bar(normalScale).margin()*density;
            float previous=-1;
            for(float progress:new float[]{0,.2f,.5f,1}){
                var p=ContactLayout.window(base,space,progress,1100,density);
                float offset=ContactLayout.handleOffset(ContactLayout.portraitHandleOffset(progress,normalScale,density),normalScale,p.scale());
                assertSame(base,p);
                assertTrue(offset>previous);
                previous=offset;
                if(progress==0)assertEquals(0,offset,0);
                if(progress==1){
                    assertEquals(10,ContactLayout.PORTRAIT_GAP_DP);
                    assertEquals(12*density,normalMargin+offset-74*density,.001f);
                    assertTrue(offset<space);
                }
            }
        }
    }
    @Test public void scarceBottomSpaceKeepsTheTopAndFitsTheRowAndHandle(){
        // At this normal scale the handle extends beyond the old reservation.
        var base=new Geometry.Placement(400,700,.25f,100,120);
        float density=2.75f,safeBottom=330,space=ContactLayout.SPACE_DP*density;
        assertTrue(ContactLayout.portraitHandleOffset(1,base.scale(),density)>space);
        float previousScale=base.scale();
        for(float progress:new float[]{.2f,.5f,1}){
            var p=ContactLayout.window(base,space,progress,safeBottom,density);
            assertEquals(base.y(),p.y(),0);
            assertEquals(base.x()+base.width()*base.scale()/2,p.x()+p.width()*p.scale()/2,.001f);
            assertTrue(p.scale()>0&&p.scale()<previousScale);
            previousScale=p.scale();
            MotionStyle.Bar bar=MotionStyle.bar(p.scale());
            float offset=ContactLayout.handleOffset(ContactLayout.portraitHandleOffset(progress,base.scale(),density),base.scale(),p.scale());
            float windowBottom=p.y()+p.height()*p.scale();
            float handleTop=windowBottom+bar.margin()*density+offset;
            assertTrue(handleTop+Math.max(1,Math.round(bar.thickness()*density))<=safeBottom+.001f);
            if(progress==1){
                float relativeScale=p.scale()/base.scale();
                assertEquals(12*density*relativeScale,handleTop-(windowBottom+74*density*relativeScale),.001f);
            }
        }
        assertSame(base,ContactLayout.window(base,space,0,safeBottom,density));
        assertSame(base,ContactLayout.window(base,0,1,safeBottom,density));
        assertThrows(IllegalArgumentException.class,()->ContactLayout.window(base,Float.NaN,1,safeBottom,density));
    }
    @Test public void landscapeContactRowFitsBesideTheFullHeightWindow(){
        var base=Geometry.place(1200,false,140,0,2670,1200,12);
        assertFalse(ContactLayout.handleOnLeft(base,152,2658));
        var p=ContactLayout.sideWindow(base,1,152,2658,3.05f,false);
        assertEquals(1176,p.height()*p.scale(),.001f);
        assertEquals(152+Math.round(64*3.05f)+10*3.05f,p.x(),.001f);
    }
    @Test public void landscapeShiftsBeforeShrinkingAndKeepsTheVerticalCenter(){
        var base=new Geometry.Placement(400,700,1,200,100);
        assertTrue(ContactLayout.handleOnLeft(base,40,620));
        assertFalse(ContactLayout.handleOnLeft(new Geometry.Placement(400,700,1,130,100),40,620));
        assertSame(base,ContactLayout.sideWindow(base,0,40,620,1,true));
        assertEquals(0,ContactLayout.sideHandleOffset(0,base.scale(),1),0);
        assertEquals(new Geometry.Placement(400,700,1,146,100),
            ContactLayout.sideWindow(base,1,40,620,1,true));
        for(boolean handleLeft:new boolean[]{false,true}){
            var p=ContactLayout.sideWindow(base,1,40,420,1,handleLeft);
            assertTrue(p.scale()<base.scale());
            assertEquals(450,p.y()+p.height()*p.scale()/2,.001f);
            float scale=p.scale()/base.scale();
            var bar=MotionStyle.bar(p.scale());
            float handleGap=bar.margin()+ContactLayout.handleOffset(ContactLayout.sideHandleOffset(1,base.scale(),1),base.scale(),p.scale());
            assertEquals(10*scale,handleGap,.001f);
            float handleRoom=handleGap+Math.max(1,Math.round(bar.thickness()));
            float contactRoom=(64+10)*scale;
            assertTrue(p.x()-(handleLeft?handleRoom:contactRoom)>=39.999f);
            assertTrue(p.x()+p.width()*p.scale()+(handleLeft?contactRoom:handleRoom)<=420.001f);
        }
    }

}
