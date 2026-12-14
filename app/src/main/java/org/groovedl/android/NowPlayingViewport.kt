package org.groovedl.android

import android.content.Context
import android.view.View
import android.view.ViewGroup

/** Window-sized cover and unchanged typography. Overflow metadata uses a marquee, never a vertical scroller. */
class NowPlayingViewport(context:Context,private val header:View,private val cover:View,private val controls:View,private val preferredCover:Int,
    private val spacing:(gap:Int)->Unit,
    private val style:(marquee:Boolean,wide:Boolean)->Unit):ViewGroup(context) {
    private var wide=false
    private var headerHeight=0
    private var controlsHeight=0
    private var artSize=0
    private var leftWidth=0
    private var lastSize=""
    private var marquee=false
    private var backgroundCover=false
    init { addView(header);addView(cover);addView(controls) }
    fun resetTextFit(){lastSize="";requestLayout()}
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        val width=MeasureSpec.getSize(widthMeasureSpec);val height=MeasureSpec.getSize(heightMeasureSpec)
        val signature="$width:$height:${resources.configuration.fontScale}"
        if(signature!=lastSize){marquee=false;lastSize=signature}
        val w=(width-paddingLeft-paddingRight).coerceAtLeast(0)
        val h=(height-paddingTop-paddingBottom).coerceAtLeast(0)
        wide=w>h*1.2f;headerHeight=dp(if(wide)44 else 52).coerceAtMost(h)
        leftWidth=if(wide)(w*.42f).toInt()else w
        // This size depends only on the window, not on the song title's length.
        artSize=minOf(preferredCover,(w-dp(32)).coerceAtLeast(0),(h-headerHeight-dp(12)).coerceAtLeast(0))
        if(wide)artSize=minOf(artSize,leftWidth,(h-headerHeight-dp(8)).coerceAtLeast(0))
        val controlWidth=if(wide)(w-leftWidth-dp(16)).coerceAtLeast(0)else w
        val available=if(wide)(h-headerHeight-dp(8)).coerceAtLeast(0)else(h-headerHeight-artSize-dp(40)).coerceAtLeast(0)
        spacing(0)
        style(marquee,wide)
        header.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(headerHeight,MeasureSpec.EXACTLY))
        controls.measure(MeasureSpec.makeMeasureSpec(controlWidth,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED))
        if(controls.measuredHeight>available&&!marquee) {
            marquee=true;style(true,wide)
            controls.measure(MeasureSpec.makeMeasureSpec(controlWidth,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED))
        }
        // Share spare height between metadata, quality, timeline and transport instead
        // of leaving it all below the buttons. Tight windows retain the compact fit.
        val gap=((available-controls.measuredHeight-dp(24))/4).coerceIn(0,dp(24))
        if(gap>0) {
            spacing(gap)
            controls.measure(MeasureSpec.makeMeasureSpec(controlWidth,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED))
        }
        controlsHeight=controls.measuredHeight
        backgroundCover=!wide&&controlsHeight>available
        // A short window uses the unchanged-size cover behind the controls, rather than resizing it.
        cover.alpha=if(backgroundCover).20f else 1f
        cover.translationZ=if(backgroundCover)-cover.elevation else 0f
        cover.measure(MeasureSpec.makeMeasureSpec(artSize,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(artSize,MeasureSpec.EXACTLY))
        setMeasuredDimension(width,height)
    }
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        val w=width-paddingLeft-paddingRight;val h=height-paddingTop-paddingBottom
        header.layout(paddingLeft,paddingTop,paddingLeft+w,paddingTop+headerHeight)
        if(wide) {
            val top=paddingTop+headerHeight+(h-headerHeight-artSize)/2
            val left=paddingLeft+(leftWidth-artSize)/2
            cover.layout(left,top,left+artSize,top+artSize)
            val x=paddingLeft+leftWidth+dp(16);val y=paddingTop+headerHeight+(h-headerHeight-controlsHeight)/2
            controls.layout(x,y,paddingLeft+w,y+controlsHeight)
        } else {
            val controlTop=if(backgroundCover)paddingTop+headerHeight+((h-headerHeight-controlsHeight)/2).coerceAtLeast(0)
                else paddingTop+headerHeight+dp(12)+artSize+dp(28)
            val artTop=paddingTop+headerHeight+dp(12)
            val x=paddingLeft+(w-artSize)/2
            cover.layout(x,artTop,x+artSize,artTop+artSize)
            controls.layout(paddingLeft,controlTop,paddingLeft+w,controlTop+controlsHeight)
        }
    }
}
