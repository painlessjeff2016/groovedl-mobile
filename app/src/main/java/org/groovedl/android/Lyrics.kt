package org.groovedl.android

import org.json.JSONObject

data class LyricLine(val timeMs:Long,val text:String)
data class LyricsDocument(val lines:List<LyricLine>,val plain:String,val source:String,val instrumental:Boolean=false) {
    fun activeLine(positionMs:Long):Int {
        var low=0;var high=lines.size
        while(low<high){val mid=(low+high)/2;if(lines[mid].timeMs<=positionMs)low=mid+1 else high=mid}
        return low-1
    }
    companion object {
        private val timestamp=Regex("\\[(\\d{1,4}):([0-5]\\d)(?:[.:](\\d{1,3}))?]")
        private val wordTime=Regex("<\\d+:[0-5]\\d(?:[.:]\\d{1,3})?>")
        fun lrc(text:String):List<LyricLine> {
            val offset=Regex("\\[offset:([+-]?\\d+)]",RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toLongOrNull()?.coerceIn(-3600000,3600000)?:0
            return text.lineSequence().take(4000).flatMap { raw ->
                val stamps=timestamp.findAll(raw).toList()
                val words=wordTime.replace(timestamp.replace(raw,""),"").trim()
                stamps.asSequence().map { match ->
                    val fraction=match.groupValues[3].padEnd(3,'0').take(3).toLongOrNull()?:0
                    LyricLine((match.groupValues[1].toLong()*60000+match.groupValues[2].toLong()*1000+fraction+offset).coerceAtLeast(0),words)
                }
            }.take(4000).sortedBy { it.timeMs }.toList()
        }
        fun parse(json:JSONObject):LyricsDocument {
            if(!json.optBoolean("found"))return LyricsDocument(emptyList(),"","Eclipse",json.optBoolean("instrumental"))
            val standard=lrc(json.optString("syncedLrc"));val enhanced=if(standard.isEmpty())lrc(json.optString("wordLrc"))else standard
            val timed=if(enhanced.isNotEmpty())enhanced else json.optJSONArray("lines")?.objects().orEmpty().take(4000).mapNotNull {
                val t=it.optDouble("t",Double.NaN);val text=it.optString("text").replace('\n',' ').trim()
                if(t.isFinite()&&t>=0&&t<=86400) LyricLine((t*1000).toLong(),text) else null
            }.sortedBy { it.timeMs }
            val plain=json.optString("plain").takeUnless { it=="null" }.orEmpty().take(250000)
            return LyricsDocument(timed,plain,json.optString("source","Eclipse").take(80),json.optBoolean("instrumental"))
        }
    }
}
