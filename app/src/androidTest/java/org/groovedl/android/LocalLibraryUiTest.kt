package org.groovedl.android

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalLibraryUiTest {
    private fun descendants(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{descendants(v.getChildAt(it))}else emptyList())
    @Test fun completeLargeCollectionCanBePagedWithoutChangingStoredOrder() {
        val inst=InstrumentationRegistry.getInstrumentation();val c=inst.targetContext;val app=c.applicationContext as GrooveApplication
        val before=app.library.list("favorites");val automatic=app.updates.automatic;app.updates.automatic=false
        val rows=List(501){Row("track","ui-native:$it","Fixture $it")};app.library.save("favorites",rows)
        val activity=inst.startActivitySync(Intent(c,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        fun click(text:String){
            val views=descendants(activity.window.decorView)
            var target:View=views.firstOrNull{it.contentDescription==text&&it.isClickable}?:views.filterIsInstance<TextView>().first{it.text.toString()==text}
            while(!target.isClickable)target=target.parent as View
            target.performClick()
        }
        try {
            inst.runOnMainSync {
                click("Library");click("Favourites")
                assertTrue(descendants(activity.window.decorView).filterIsInstance<TextView>().any{it.text.toString()=="1–200 of 501"})
                click("Next 200");assertTrue(descendants(activity.window.decorView).filterIsInstance<TextView>().any{it.text.toString()=="201–400 of 501"})
                click("Next 200");assertTrue(descendants(activity.window.decorView).filterIsInstance<TextView>().any{it.text.toString()=="Fixture 500"})
                assertEquals(rows,app.library.list("favorites"))
            }
        }finally{inst.runOnMainSync{activity.finish()};app.library.save("favorites",before);app.updates.automatic=automatic}
    }
}
