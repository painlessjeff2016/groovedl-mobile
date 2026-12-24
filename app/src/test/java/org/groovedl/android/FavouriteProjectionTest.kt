package org.groovedl.android

import org.groovedl.server.*
import org.junit.Assert.*
import org.junit.Test

class FavouriteProjectionTest {
    private val row=FavouriteProjection.catalogue(Row("track","radio:Case:opaque","Song","Artist"))
    private fun remote(r:Row=row,revision:Long=1)=RemoteRecord(FavouriteProjection.key(r),r.kind,revision,false,FavouriteProjection.metadata(r))
    private fun plan(local:List<Row>,remote:List<RemoteRecord>,base:List<RemoteRecord> = emptyList())=FavouriteProjection.plan(local,remote,base.associateBy{it.key})
    @Test fun explicitArtistAndAlbumTuplesUseTheSameSafeConvention(){for(kind in listOf("artist","album")){val r=FavouriteProjection.catalogue(Row(kind,"opaque:Case","Title"));assertEquals(kind,FavouriteProjection.row(remote(r)).kind)}}
    @Test fun legacyBareIdentityIsNotGuessed(){assertEquals(1,plan(listOf(Row("track","123","Legacy")),emptyList()).blocked.size)}
    @Test fun colonBearingCanonicalIdentityRoundTrips(){assertEquals("tido:track:radio:Case:opaque",FavouriteProjection.key(row));assertEquals(row,FavouriteProjection.row(remote()))}
    @Test fun explicitCreateAndDownloadAreSeparate(){assertEquals(1,plan(listOf(row),emptyList()).uploads);assertEquals(1,plan(emptyList(),listOf(remote())).downloads)}
    @Test fun equalMetadataDoesNotEcho(){val r=remote();assertTrue(plan(listOf(row),listOf(r),listOf(r)).changes.isEmpty())}
    @Test fun duplicateOccurrencesAreRetainedAndBlocked(){val p=plan(listOf(row,row),emptyList());assertEquals(2,p.retained);assertTrue(p.changes.isEmpty());assertFalse(p.blocked.isEmpty())}
    @Test fun absenceIsNotRemoteDeletion(){assertTrue(plan(listOf(row),emptyList(),listOf(remote())).changes.isEmpty())}
    @Test fun explicitLocalRemovalCreatesTombstone(){val r=remote();val p=plan(emptyList(),listOf(r),listOf(r));assertEquals(1,p.uploads);assertTrue(p.changes.single().deleted)}
    @Test fun explicitRemoteTombstoneRemovesOnlyPreviouslyProjectedValue(){val r=remote();val tomb=RemoteRecord(r.key,r.kind,2,true,ExactJson.obj());val p=plan(listOf(row),listOf(tomb),listOf(r));assertEquals(1,p.downloads);assertTrue(p.changes.single().deleted)}
    @Test fun concurrentDirtyValuesNeverBlindlyOverwrite(){val r=remote();val p=plan(listOf(row.copy(title="Local")),listOf(remote(row.copy(title="Remote"),2)),listOf(r));assertTrue(p.changes.isEmpty());assertFalse(p.blocked.isEmpty())}
    @Test fun quarantineAndForeignMetadataRemainBlocked(){val r=remote();for(x in listOf(RemoteRecord(r.key,r.kind,2,false,JsonValue.Null,true),RemoteRecord("unrelated","track",3,false,ExactJson.obj("title" to JsonValue.Str("Other"))))){assertTrue(plan(listOf(row),listOf(x)).blocked.isNotEmpty())}}
    @Test fun projectionNeverTransmitsArtworkStreamOrArbitraryOpaque(){val r=row.copy(artwork="https://example.test/art",opaque=row.opaque.dropLast(1)+",\"unrecognized\":9007199254740993}");val raw=ExactJson.encode(FavouriteProjection.metadata(r));assertFalse(raw.contains("artwork"));assertFalse(raw.contains("unrecognized"));assertTrue(r.opaque.contains("9007199254740993"))}
    @Test fun reservedMetadataBlocksWithoutExposingValue(){val r=row.copy(opaque=row.opaque.dropLast(1)+",\"accountToken\":\"PRIVATE_SENTINEL\"}");val error=runCatching{FavouriteProjection.metadata(r)}.exceptionOrNull()!!;assertFalse(error.message!!.contains("PRIVATE_SENTINEL"))}
}
