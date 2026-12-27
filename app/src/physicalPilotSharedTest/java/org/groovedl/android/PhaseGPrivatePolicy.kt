package org.groovedl.android

import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.groovedl.server.ServerOrigin
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.Inet6Address
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit

/** Test tooling only: compiled into unit/physical instrumentation, never a distribution APK. */
internal object PhaseGPrivatePolicy {
    fun fromJson(origin:String,raw:JSONObject):Route {
        val mode=raw.get("mode");require(mode is String)
        require(raw.keys().asSequence().toSet()==if(mode=="tailscale-node")setOf("mode","addresses")else setOf("mode"))
        val addresses=if(mode=="tailscale-node"){
            val list=raw.get("addresses");require(list is JSONArray)
            (0 until list.length()).map{list.get(it).also{v->require(v is String)} as String}
        }else emptyList()
        return Route(origin,mode,addresses)
    }
    fun privateAddress(address:InetAddress):Boolean {
        val b=address.address.map{it.toInt() and 255}
        return if(b.size==4)b[0]==10||b[0]==172&&b[1] in 16..31||b[0]==192&&b[1]==168
        else b.size==16&&(b[0] and 254)==252&&(address as Inet6Address).scopeId==0
    }
    private fun tailnetAddress(address:InetAddress):Boolean {
        val b=address.address.map{it.toInt() and 255}
        return if(b.size==4)b[0]==100&&b[1] in 64..127
        else b.take(6)==listOf(0xfd,0x7a,0x11,0x5c,0xa1,0xe0)
    }
    private fun canonical(address:InetAddress):String {
        val b=address.address.map{it.toInt() and 255}
        if(b.size==4)return b.joinToString(".")
        val words=(0..7).map{(b[it*2]*256+b[it*2+1]).toString(16)}
        var start=-1;var length=1;var at=0
        while(at<8){if(words[at]!="0"){at++;continue};val first=at;while(at<8&&words[at]=="0")at++;if(at-first>length){start=first;length=at-first}}
        return if(start<0)words.joinToString(":") else words.take(start).joinToString(":")+"::"+words.drop(start+length).joinToString(":")
    }
    private fun literal(value:String):InetAddress {
        require(value.isNotEmpty()&&value==value.lowercase()&&'%' !in value)
        val address=if(':' in value){require(value.matches(Regex("[0-9a-f:]+")));InetAddress.getByName(value).also{require(it.address.size==16)}}
        else {require(value.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+")));val b=value.split('.').map{it.toInt().also{n->require(n in 0..255)}};InetAddress.getByAddress(b.map{it.toByte()}.toByteArray())}
        require(canonical(address)==value);return address
    }
    class Route(val origin:String,val mode:String,val addresses:List<String> = emptyList()) {
        val host:String
        private val pins:Set<InetAddress>?
        init {
            require(ServerOrigin.parse(origin).value==origin);host=URI(origin).host
            require(host!="localhost"&&!host.endsWith(".localhost")&&!host.endsWith(".test")&&!host.endsWith(".invalid"))
            pins=when(mode){
                "rfc1918-ula"->{require(addresses.isEmpty());null}
                "tailscale-node"->{
                    require(host.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.ts\\.net")))
                    require(addresses.size in 1..2&&addresses==addresses.distinct().sorted())
                    addresses.map{literal(it)}.also{ips->require(ips.all{tailnetAddress(it)}&&ips.map{it.address.size}.distinct().size==ips.size)}.toSet()
                }
                else->error("Unreviewed pilot route")
            }
        }
        fun requireAnswers(hostname:String,answers:List<InetAddress>):List<InetAddress> {
            require(hostname==host&&answers.isNotEmpty())
            require(answers.all{(it !is Inet6Address||it.scopeId==0)&&(pins?.contains(it)?:privateAddress(it))})
            return answers.distinct()
        }
    }
    class ReviewedDns(private val route:Route,private val resolver:Dns=Dns.SYSTEM):Dns {
        override fun lookup(hostname:String):List<InetAddress> {require(hostname==route.host);return route.requireAnswers(hostname,resolver.lookup(hostname))}
    }
    fun client(route:Route,resolver:Dns=Dns.SYSTEM):OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY).cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectionPool(ConnectionPool(0,1,TimeUnit.NANOSECONDS))
        .connectTimeout(15,TimeUnit.SECONDS).readTimeout(25,TimeUnit.SECONDS).dns(ReviewedDns(route,resolver)).build()
}
