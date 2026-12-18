package org.groovedl.server

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ResourceStorageTest {
    private fun context():Context {
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        return object:ContextWrapper(base){override fun getNoBackupFilesDir()=File(base.noBackupFilesDir,"resource-test-"+id).apply{mkdirs()};val id=UUID.randomUUID().toString()}
    }
    private val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","synthetic","00000000-0000-4000-8000-000000000011")
    @Test fun largeExactValuesAndAtomicCursorSurviveReopenAndRollback() {
        val c=context()
        try {
            val raw="{\"name\":\"Large\",\"tracks\":[],\"opaque\":\""+"é".repeat(400000)+"\",\"n\":9007199254740993,\"literal\":{\"\u0024serde_json::private::Number\":\"9\"}}"
            var s=SQLiteResourceStorage(c)
            s.transaction(p,Resource.LIBRARY,{it()}){t->t.put("remote/large",raw);t.put("cursor","9223372036854775807")}
            s.close();s=SQLiteResourceStorage(c)
            s.transaction(p,Resource.LIBRARY,{it()}){t->assertEquals(raw,t.get("remote/large"));assertEquals("9223372036854775807",t.get("cursor"))}
            try{s.transaction(p,Resource.LIBRARY,{throw StaleSession()}){t->t.put("remote/large","changed");t.put("cursor","0")};fail()}catch(_:StaleSession){}
            s.close();s=SQLiteResourceStorage(c)
            s.transaction(p,Resource.LIBRARY,{it()}){t->assertEquals(raw,t.get("remote/large"));assertEquals("9223372036854775807",t.get("cursor"))}
            s.transaction(p.copy(account="other"),Resource.LIBRARY,{it()}){t->assertNull(t.get("remote/large"));assertNull(t.get("cursor"))}
            s.close()
        }finally{c.noBackupFilesDir.deleteRecursively()}
    }
    @Test fun exceptionsAtDurableBoundariesHaveUnambiguousRecovery() {
        val c=context()
        try {
            for(point in listOf("before-commit","after-commit")) {
                val key="value-$point"
                val s=SQLiteResourceStorage(c){if(it==point)throw StorageFailure()}
                try{s.transaction(p,Resource.FAVOURITES,{it()}){t->t.put(key,"retained");t.put("cursor-$point","7")};fail()}catch(_:StorageFailure){}
                s.close()
                SQLiteResourceStorage(c).use{next->next.transaction(p,Resource.FAVOURITES,{it()}){t->assertEquals(if(point=="after-commit")"retained"else null,t.get(key));assertEquals(if(point=="after-commit")"7"else null,t.get("cursor-$point"))}}
            }
        }finally{c.noBackupFilesDir.deleteRecursively()}
    }
    @Test fun partitionVersionIncludesOtherResourcesWithoutTouchingReadOnlyTransactions() {
        val c=context()
        try{SQLiteResourceStorage(c).use{s->
            val before=s.transaction(p,Resource.FAVOURITES,{it()}){it.partitionVersion}
            assertEquals(before,s.transaction(p,Resource.LIBRARY,{it()}){it.partitionVersion})
            s.transaction(p,Resource.SONGS,{it()}){it.put("remote/test","{}")}
            assertEquals(before+1,s.transaction(p,Resource.PROFILES,{it()}){it.partitionVersion})
        }}finally{c.noBackupFilesDir.deleteRecursively()}
    }
}
