package org.groovedl.android

import java.net.InetAddress

/** Instrumentation-only routing restrictions. Never changes trust anchors or hostname verification. */
internal object PhaseGPrivatePolicy {
    fun privateAddress(address:InetAddress):Boolean {
        val bytes=address.address.map{it.toInt() and 255}
        return if(bytes.size==4)bytes[0]==10||bytes[0]==172&&bytes[1] in 16..31||bytes[0]==192&&bytes[1]==168
        else bytes.size==16&&(bytes[0] and 254)==252
    }
}
