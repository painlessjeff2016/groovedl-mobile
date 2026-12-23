package org.groovedl.server

import android.content.Context

/** Complete B ownership + portable-draft scope for BOTH generations, held before C writer. */
interface GenerationLocalEvidence:RecoveryEvidence {
    val oldPartition:PartitionKey
    val freshPartition:PartitionKey
}
/** Local B owner -> draft SQLite writer -> C writer -> vault -> manager state.
 * Old drafts are read with the new authenticated context, never an old credential bypass.
 */
class SQLiteGenerationEvidence(context:Context,private val access:ResourceAccess,
    private val local:GenerationLocalEvidence):GenerationLocalEvidence,AutoCloseable {
    private val storage=SQLiteResourceStorage.drafts(context)
    override val oldPartition=local.oldPartition
    override val freshPartition=local.freshPartition
    init {need(access.partition==freshPartition)}
    override fun <T> withLease(block:(()->JsonValue)->T):T=local.withLease{readLocal->
        access.check();need(access.partition==freshPartition)
        storage.transaction(freshPartition,Resource.LIBRARY,{commit->access.commit({need(access.partition==freshPartition)},commit)}){t->
            var budget=0L
            fun drafts(p:PartitionKey):JsonValue=JsonValue.Arr(t.at(p,Resource.LIBRARY).let{v->
                (v.names("draft/")+v.names("draft-history/")).map{name->
                    val raw=v.get(name)!!;budget+=raw.toByteArray(Charsets.UTF_8).size+name.length+64L;need(budget<=20971520)
                    ExactJson.obj("id" to ExactJson.text(name),"record" to ExactJson.parse(raw,3_100_000,4096))
                }
            })
            val oldDrafts=drafts(oldPartition);val freshDrafts=drafts(freshPartition)
            block {
                need(local.oldPartition==oldPartition&&local.freshPartition==freshPartition)
                val b=readLocal().objectFields();keys(b,"old","fresh")
                val value=ExactJson.obj("old" to ExactJson.obj("ownership" to b.required("old"),"drafts" to oldDrafts),"fresh" to ExactJson.obj("ownership" to b.required("fresh"),"drafts" to freshDrafts))
                need(bytes(value).size<=20971520);value
            }
        }
    }
    override fun close()=storage.close()
}
