package local.blackmamba.vpn;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

/** Power and the labeled switch share a centerline. The action occupies only trailing space. */
final class FullAutoRow extends FrameLayout {
 private final int gap;
 private boolean stacked;
 FullAutoRow(Context context,int gap){super(context);this.gap=gap;}
 @Override protected void onMeasure(int widthSpec,int heightSpec){
  super.onMeasure(widthSpec,heightSpec);
  View mode=getChildAt(0),action=getChildAt(1);
  int width=getMeasuredWidth(),m=mode.getMeasuredWidth(),a=action.getMeasuredWidth();
  stacked=(width-m)/2<gap+a;
  int h=mode.getMeasuredHeight();
  if(action.getVisibility()==VISIBLE)h=stacked?h+action.getMeasuredHeight():Math.max(h,action.getMeasuredHeight());
  setMeasuredDimension(width,resolveSize(h,heightSpec));
 }
 @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
  View mode=getChildAt(0),action=getChildAt(1);int w=r-l,m=mode.getMeasuredWidth(),a=action.getMeasuredWidth();
  int x=(w-m)/2,y=stacked?0:(getHeight()-mode.getMeasuredHeight())/2;
  mode.layout(x,y,x+m,y+mode.getMeasuredHeight());
  int ax=stacked?(w-a)/2:getLayoutDirection()==LAYOUT_DIRECTION_RTL?x-gap-a:x+m+gap;
  int ay=stacked?mode.getBottom():(getHeight()-action.getMeasuredHeight())/2;
  action.layout(ax,ay,ax+a,ay+action.getMeasuredHeight());
 }
}
