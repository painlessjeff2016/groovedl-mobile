package org.groovedl.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.net.InetAddress

@RunWith(Parameterized::class)
class PhaseGRoutingFixturesTest(private val name:String,private val case:JSONObject) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name="{0}") fun cases():List<Array<Any>> {
            val raw=PhaseGRoutingFixturesTest::class.java.getResourceAsStream("/routing-v1.json")!!.bufferedReader().use{it.readText()}
            val cases=JSONObject(raw).getJSONArray("cases")
            return (0 until cases.length()).map{cases.getJSONObject(it).let{c->arrayOf(c.getString("name"),c)}}
        }
    }
    @Test fun sharedContract(){
        val accepted=try{
            val route=PhaseGPrivatePolicy.fromJson(case.getString("origin"),case.getJSONObject("routing"))
            val raw=case.getJSONArray("answers");route.requireAnswers(route.host,(0 until raw.length()).map{InetAddress.getByName(raw.getString(it))});true
        }catch(_:Exception){false}
        assertEquals(name,case.getBoolean("allowed"),accepted)
    }
}
