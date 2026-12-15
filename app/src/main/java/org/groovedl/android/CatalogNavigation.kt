package org.groovedl.android

import java.text.Normalizer
import java.util.Locale

/** Resolve catalogue relations without selecting the first fuzzy search result. */
object CatalogNavigation {
    fun normalized(value:String)=Normalizer.normalize(value,Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+")," ").trim().replace(Regex("\\s+")," ")
    fun creditMatches(credit:String,artist:String):Boolean {
        val name=normalized(artist);if(name.isEmpty())return false
        if(normalized(credit)==name)return true
        return credit.split(Regex("\\s*(?:,|\\s&\\s|\\sfeat\\.?\\s|\\sfeaturing\\s|\\swith\\s)\\s*",RegexOption.IGNORE_CASE)).any { normalized(it)==name }
    }
    fun knownArtists(row:Row):List<Row> = if(row.kind=="artist")listOf(row)else row.artists.filter { it.id.isNotBlank() }.distinctBy { it.id }.map {
        Row("artist",it.id,it.name.ifBlank { row.artist.ifBlank { "Artist" } })
    }
    fun artistMatches(row:Row,candidates:List<Row>):List<Row> {
        val artists=candidates.filter { it.kind=="artist" }.distinctBy { it.id }
        val exact=artists.filter { normalized(it.title)==normalized(row.artist) }
        return exact.ifEmpty { artists.filter { creditMatches(row.artist,it.title) } }
    }
    fun albumTitles(row:Row,candidates:List<Row>):List<Row> = candidates.filter {
        it.kind=="album"&&row.album.isNotBlank()&&normalized(it.title)==normalized(row.album)
    }.distinctBy { it.id }
    fun albumMatches(row:Row,candidates:List<Row>):List<Row> = albumTitles(row,candidates).filter {
            (row.artist.isBlank()||creditMatches(it.artist,row.artist)||creditMatches(row.artist,it.artist)||
                row.artists.any { ref -> creditMatches(it.artist,ref.name) })
    }.distinctBy { it.id }
    fun inherit(parent:Row,child:Row):Row {
        val refs=child.artists.ifEmpty {
            val available=if(parent.kind=="artist")listOf(ArtistRef(parent.id,parent.title))else parent.artists
            available.filter { child.artist.isBlank()||creditMatches(child.artist,it.name) }
        }
        return child.copy(albumId=if(child.kind=="track"&&parent.kind=="album")parent.id else child.albumId,artists=refs)
    }
}
