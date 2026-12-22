package org.groovedl.server

/** Local metadata only; unhydrated canonical events stay durable in HistoryEngine. */
class HydratedHistory(val eventId:String,val track:MediaRef,val at:Long,val heard:Long,val recording:Recording)
object HistoryTaste {
    fun project(events:List<ListeningEvent>,catalogue:Map<MediaRef,Recording>,limit:Int=1000):List<HydratedHistory> {
        need(limit in 0..1000)
        val unique=linkedMapOf<String,ListeningEvent>()
        for(event in events){val old=unique.putIfAbsent(event.id,event);need(old==null||StructuralJson.equal(old.json(),event.json()))}
        return unique.values.sortedByDescending{it.at}.mapNotNull{event->catalogue[event.track]?.takeIf{it.ref==event.track}?.let{HydratedHistory(event.id,event.track,event.at,event.heard,it)}}.take(limit)
    }
}
