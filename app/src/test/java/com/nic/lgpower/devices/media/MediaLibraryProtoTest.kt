package com.nic.lgpower.devices.media

import com.nic.lgpower.core.SettingsBackup
import com.nic.lgpower.devices.jellyfin.JellyfinProto
import com.nic.lgpower.devices.kodi.KodiProto
import com.nic.lgpower.devices.plex.PlexProto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLibraryProtoTest {

    @Test
    fun kodi_parsesMoviesShowsSeasonsEpisodesAndOpenPayloads() {
        val ep = KodiProto.parseEndpoint("192.168.1.50:8080")!!
        val moviesJson = """
            {"jsonrpc":"2.0","id":1,"result":{"movies":[
              {"movieid":42,"title":"Dune: Part Two","year":2024,"runtime":9960,"rating":8.6,"plot":"Arrakis saga","art":{"poster":"image://http%3A%2F%2Fimg%2Fdune.jpg/"}}
            ]}}
        """.trimIndent()
        val movies = KodiProto.parseMovies(moviesJson, ep, "Basic dGVzdA==")
        assertEquals(1, movies.size)
        assertEquals("Dune: Part Two", movies[0].title)
        assertEquals(2024, movies[0].year)
        assertEquals(166, movies[0].runtimeMinutes)
        assertEquals("8.6", movies[0].rating)
        assertEquals("42", movies[0].playKey)
        assertEquals(MediaItemKind.MOVIE, movies[0].kind)
        assertTrue(movies[0].posterUrl!!.startsWith("http://192.168.1.50:8080/image/"))

        val showsJson = """
            {"jsonrpc":"2.0","id":1,"result":{"tvshows":[
              {"tvshowid":7,"title":"Severance","year":2022,"season":2,"rating":8.7}
            ]}}
        """.trimIndent()
        val shows = KodiProto.parseTvShows(showsJson, ep)
        assertEquals(1, shows.size)
        assertEquals(MediaItemKind.SHOW, shows[0].kind)
        assertEquals("2 Seasons", shows[0].subtitle)

        val seasonsJson = """
            {"jsonrpc":"2.0","id":1,"result":{"seasons":[
              {"season":1,"label":"Season 1","showtitle":"Severance","episode":9}
            ]}}
        """.trimIndent()
        val seasons = KodiProto.parseSeasons(seasonsJson, tvShowId = 7, ep)
        assertEquals(1, seasons.size)
        assertEquals("7", seasons[0].parentId)
        assertEquals(1, seasons[0].seasonNumber)

        val epsJson = """
            {"jsonrpc":"2.0","id":1,"result":{"episodes":[
              {"episodeid":101,"title":"Good News About Hell","showtitle":"Severance","season":1,"episode":1,"runtime":3420}
            ]}}
        """.trimIndent()
        val eps = KodiProto.parseEpisodes(epsJson, ep)
        assertEquals(1, eps.size)
        assertEquals(1, eps[0].seasonNumber)
        assertEquals(1, eps[0].episodeNumber)
        assertEquals("101", eps[0].playKey)

        assertTrue(KodiProto.playerOpenMovieJson(42).contains("\"movieid\":42"))
        assertTrue(KodiProto.playerOpenEpisodeJson(101).contains("\"episodeid\":101"))
        assertTrue(KodiProto.playerOpenAlbumJson(9).contains("\"albumid\":9"))
    }

    @Test
    fun jellyfin_parsesUserIdViewsAndLibraryItems() {
        val ep = JellyfinProto.parseEndpoint("192.168.1.60:8096")!!
        assertEquals("user123", JellyfinProto.parseUserId("""{"Id":"user123","Name":"Derek"}"""))
        assertEquals("user456", JellyfinProto.parseUserId("""[{"Id":"user456","Name":"Admin"}]"""))

        val viewsJson = """
            {"Items":[
              {"Id":"libMovies","Name":"Movies","CollectionType":"movies"},
              {"Id":"libShows","Name":"TV Shows","CollectionType":"tvshows"}
            ]}
        """.trimIndent()
        val views = JellyfinProto.parseLibraryViews(viewsJson)
        assertEquals(3, views.size)
        assertEquals(MediaSectionKind.RECENT, views[0].kind)
        assertEquals("Movies", views[1].title)
        assertEquals(MediaSectionKind.SHOWS, views[2].kind)

        val itemsJson = """
            {"Items":[
              {"Id":"item1","Name":"Interstellar","Type":"Movie","ProductionYear":2014,"RunTimeTicks":101400000000,"CommunityRating":8.7,"Overview":"Space","ImageTags":{"Primary":"abc"}},
              {"Id":"ep2","Name":"Pilot","Type":"Episode","SeriesId":"ser9","SeriesName":"The Expanse","ParentIndexNumber":1,"IndexNumber":1,"RunTimeTicks":27000000000}
            ]}
        """.trimIndent()
        val items = JellyfinProto.parseLibraryItems(itemsJson, ep, "MediaBrowser Token=\"t\"")
        assertEquals(2, items.size)
        assertEquals("Interstellar", items[0].title)
        assertEquals(169, items[0].runtimeMinutes)
        assertEquals("http://192.168.1.60:8096/Items/item1/Images/Primary?maxWidth=320&quality=85", items[0].posterUrl)
        assertEquals(MediaItemKind.EPISODE, items[1].kind)
        assertEquals("The Expanse", items[1].subtitle)
        assertEquals("http://192.168.1.60:8096/Items/ser9/Images/Primary?maxWidth=320&quality=85", items[1].posterUrl)
    }

    @Test
    fun plex_parsesServerDiscoverySectionsItemsSearchAndPlayMediaUrl() {
        val srvEp = PlexProto.parseServerEndpoint("192.168.1.70")!!
        assertEquals(32400, srvEp.port)
        assertNull(PlexProto.parseServerEndpoint("8.8.8.8:32400"))

        val gdmPacket = """
            HTTP/1.0 200 OK
            Content-Type: plex/media-server
            Name: Home NAS
            Port: 32400
            Resource-Identifier: machine-abc-123
        """.trimIndent()
        val srv = PlexProto.parseGdmServerResponse(gdmPacket, "192.168.1.70")
        assertNotNull(srv)
        assertEquals("Home NAS", srv!!.name)
        assertEquals("machine-abc-123", srv.machineIdentifier)
        assertEquals("192.168.1.70:32400", srv.address)

        assertEquals("mid99", PlexProto.parseServerMachineId("""{"MediaContainer":{"machineIdentifier":"mid99"}}"""))
        assertEquals("midXml", PlexProto.parseServerMachineId("""<MediaContainer machineIdentifier="midXml"/>"""))

        val sectionsJson = """
            {"MediaContainer":{"Directory":[
              {"key":"1","title":"Films","type":"movie"},
              {"key":"2","title":"Series","type":"show"}
            ]}}
        """.trimIndent()
        val sections = PlexProto.parseLibrarySections(sectionsJson)
        assertEquals(3, sections.size)
        assertEquals(MediaSectionKind.RECENT, sections[0].kind)
        assertEquals("1", sections[1].id)
        assertEquals(MediaSectionKind.SHOWS, sections[2].kind)

        val metaJson = """
            {"MediaContainer":{"Metadata":[
              {"ratingKey":"555","title":"Blade Runner 2049","type":"movie","year":2017,"duration":9840000,"audienceRating":8.0,"summary":"Replicant","thumb":"/library/metadata/555/thumb/1"}
            ]}}
        """.trimIndent()
        val items = PlexProto.parseMetadataItems(metaJson, srvEp, token = "tok1")
        assertEquals(1, items.size)
        assertEquals("555", items[0].playKey)
        assertEquals(164, items[0].runtimeMinutes)
        assertTrue(items[0].posterUrl!!.contains("/photo/:/transcode"))

        val playerEp = PlexProto.parseEndpoint("192.168.1.227:32500")!!
        val playUrl = PlexProto.playMediaUrl(playerEp, srvEp, "machine-abc-123", "555", "video", "tok1", commandId = 9)
        assertTrue(playUrl.startsWith("http://192.168.1.227:32500/player/playback/playMedia?"))
        assertTrue(playUrl.contains("machineIdentifier=machine-abc-123"))
        assertTrue(playUrl.contains("address=192.168.1.70"))
        assertTrue(playUrl.contains("port=32400"))
        assertTrue(playUrl.contains("token=tok1"))

        assertFalse(
            "plex_server_addr_ pref should be included in .tvpower backups",
            SettingsBackup.isExcludedKey("plex_server_addr_p1"),
        )
    }
}
