package org.groovedl.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogNavigationTest {
    private val song=Row("track","t","Song","Muse","Origin of Symmetry")
    @Test fun nestedRelationsSurviveSavedTrackRoundTrips() {
        val row=Row.catalog(JSONObject("""{"id":"t","title":"Song","artists":[{"id":"a","name":"Muse"}],"album":{"id":"b","title":"Origin of Symmetry"}}"""),"track")
        assertEquals("b",row.albumId);assertEquals(listOf(ArtistRef("a","Muse")),row.artists)
        assertEquals(row,Row.saved(row.json()));assertEquals("a",CatalogNavigation.knownArtists(row).single().id)
    }
    @Test fun oldSavedRowsRemainReadableWithoutRelationIds() {
        val row=Row.saved(JSONObject("""{"kind":"track","id":"t","title":"Song","artist":"Muse","album":"Origin of Symmetry"}"""))
        assertEquals(song,row);assertTrue(row.artists.isEmpty());assertEquals("",row.albumId)
    }
    @Test fun albumChildrenInheritTheirActualAlbumIdAndArtistReferences() {
        val album=Row("album","b","Origin of Symmetry","Muse",artists=listOf(ArtistRef("a","Muse")))
        val track=CatalogNavigation.inherit(album,song)
        assertEquals("b",track.albumId);assertEquals(album.artists,track.artists)
        val other=CatalogNavigation.inherit(album,song.copy(artist="Someone else"))
        assertTrue(other.artists.isEmpty());assertEquals("b",other.albumId)
    }
    @Test fun artistAlbumsInheritTheKnownArtistIdWithoutInventingAnAlbumRelation() {
        val album=CatalogNavigation.inherit(Row("artist","a","Muse"),Row("album","b","Origin of Symmetry","Muse"))
        assertEquals(listOf(ArtistRef("a","Muse")),album.artists);assertEquals("",album.albumId)
    }
    @Test fun bandsWithCommasAndAmpersandsPreferTheExactArtist() {
        val row=song.copy(artist="Earth, Wind & Fire")
        val exact=Row("artist","ewf","Earth, Wind & Fire")
        assertEquals(listOf(exact),CatalogNavigation.artistMatches(row,listOf(Row("artist","wind","Wind"),exact)))
    }
    @Test fun collaborationNamesCanOfferBothCreditedArtists() {
        val a=Row("artist","a","Apocalyptica");val b=Row("artist","b","Brent Smith")
        assertEquals(listOf(a,b),CatalogNavigation.artistMatches(song.copy(artist="Apocalyptica & Brent Smith"),listOf(a,b,Row("artist","wrong","Creed"))))
    }
    @Test fun partialArtistNamesAreNotSilentlyOpened() {
        assertTrue(CatalogNavigation.artistMatches(song,listOf(Row("artist","wrong","Muse Tribute"))).isEmpty())
    }
    @Test fun albumsMustMatchTheTitleEditionAndArtist() {
        val right=Row("album","b","Origin of Symmetry","Muse")
        val candidates=listOf(Row("album","wrong-artist","Origin of Symmetry","Another artist"),Row("album","edition","Origin of Symmetry (Remastered)","Muse"),right)
        assertEquals(listOf(right),CatalogNavigation.albumMatches(song,candidates))
    }
    @Test fun compilationTitleCandidatesNeedRecordingMembershipVerification() {
        val compilation=Row("album","compilation","Origin of Symmetry","Various Artists")
        assertTrue(CatalogNavigation.albumMatches(song,listOf(compilation)).isEmpty())
        assertEquals(listOf(compilation),CatalogNavigation.albumTitles(song,listOf(compilation)))
    }
    @Test fun knownCollaboratorsStayDistinctAndDoNotDependOnSearch() {
        val track=song.copy(artists=listOf(ArtistRef("one","One"),ArtistRef("two","Two"),ArtistRef("one","One")))
        assertEquals(listOf("one","two"),CatalogNavigation.knownArtists(track).map { it.id })
    }
}
