package org.groovedl.android

/** Accepted qualification v2; legacy admission is exclusively for retained tracker evidence. */
object HistoryQualification {
    fun threshold(duration:Long?):Long=if(duration!=null&&duration>0)(duration/2).coerceIn(1000,30000)else 30000
    fun valid(heard:Long,duration:Long?,provenance:String):Boolean {
        if(heard !in 0..86400000)return false
        return when(provenance){
            "legacy_qualified"->duration==null&&heard>=1000
            "measured"->(duration==null||duration in 1..86400000)&&heard>=threshold(duration)
            else->false
        }
    }
}
