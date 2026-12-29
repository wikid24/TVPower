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
        assertTrue("Transient delegation token must be forwarded to Plex player", playUrl.contains("&token=tok1"))

        val httpsSrv = PlexProto.parseEndpoint("https://192.168.1.70:32400")!!
        assertEquals("https://192.168.1.70:32400", httpsSrv.origin())
        val httpsPlay = PlexProto.playMediaUrl(playerEp, httpsSrv, "machine-abc-123", "555", "video", commandId = 10)
        assertTrue(httpsPlay.contains("protocol=https"))
        assertFalse("Blank token should omit &token= query parameter", httpsPlay.contains("&token="))

        assertFalse(
            "plex_server_addr_ pref should be included in .tvpower backups",
            SettingsBackup.isExcludedKey("plex_server_addr_p1"),
        )
    }

    @Test
    fun nowPlaying_timeFormattingAndKodiPlexJellyfinSeekParsing() {
        assertEquals("0:00", MediaNowPlaying.formatTime(-5_000L))
        assertEquals("0:42", MediaNowPlaying.formatTime(42_000L))
        assertEquals("17:05", MediaNowPlaying.formatTime(17 * 60_000L + 5_000L))
        assertEquals("2:04:09", MediaNowPlaying.formatTime((2 * 3600L + 4 * 60L + 9L) * 1000L))

        // 1. Kodi Now Playing + exact millisecond seek JSON
        val kodiEp = KodiProto.parseEndpoint("192.168.1.50:8080")!!
        val propsJson = """
            {"jsonrpc":"2.0","id":1,"result":{
              "time":{"hours":0,"minutes":12,"seconds":34,"milliseconds":500},
              "totaltime":{"hours":1,"minutes":0,"seconds":0,"milliseconds":0},
              "speed":1,"canseek":true
            }}
        """.trimIndent()
        val itemJson = """
            {"jsonrpc":"2.0","id":1,"result":{"item":{
              "title":"Half Loop","showtitle":"Severance","season":1,"episode":2,
              "art":{"poster":"image://http%3A%2F%2Fimg%2Fsev.jpg/"}
            }}}
        """.trimIndent()
        val kodiNp = KodiProto.parseNowPlaying(propsJson, itemJson, playerId = 1, endpoint = kodiEp)
        assertNotNull(kodiNp)
        assertEquals("Half Loop", kodiNp!!.title)
        assertEquals("Severance · S01E02", kodiNp.subtitle)
        assertTrue(kodiNp.playing)
        assertEquals(754_500L, kodiNp.positionMs)
        assertEquals(3_600_000L, kodiNp.durationMs)
        assertTrue(kodiNp.canSeek)
        assertTrue(kodiNp.posterUrl!!.startsWith("http://192.168.1.50:8080/image/"))
        val seekJson = KodiProto.playerSeekTimeJson(1, 3_661_250L)
        assertTrue(seekJson.contains("\"hours\":1"))
        assertTrue(seekJson.contains("\"minutes\":1"))
        assertTrue(seekJson.contains("\"seconds\":1"))
        assertTrue(seekJson.contains("\"milliseconds\":250"))

        // 2. Jellyfin session Now Playing parsing
        val jfEp = JellyfinProto.parseEndpoint("192.168.1.60:8096")!!
        val sessionsJson = """
            [{"Id":"sess1","DeviceName":"Shield","Client":"Android TV","SupportsRemoteControl":true,
              "PlayState":{"VolumeLevel":60,"IsMuted":false,"IsPaused":true,"CanSeek":true,"PositionTicks":1200000000},
              "NowPlayingItem":{"Id":"ep5","Name":"Pilot","Type":"Episode","SeriesId":"ser1","SeriesName":"The Expanse","ParentIndexNumber":1,"IndexNumber":1,"RunTimeTicks":30000000000}
            }]
        """.trimIndent()
        val sessions = JellyfinProto.parseSessions(sessionsJson, jfEp, "MediaBrowser Token=\"t\"")
        assertEquals(1, sessions.size)
        val jfNp = sessions[0].nowPlaying
        assertNotNull(jfNp)
        assertEquals("Pilot", jfNp!!.title)
        assertEquals("The Expanse · S01E01", jfNp.subtitle)
        assertFalse(jfNp.playing)
        assertEquals(120_000L, jfNp.positionMs)
        assertEquals(3_000_000L, jfNp.durationMs)
        assertTrue(jfNp.canSeek)
        assertEquals("http://192.168.1.60:8096/Items/ser1/Images/Primary?maxWidth=320&quality=85", jfNp.posterUrl)

        // 3. Plex timeline position/duration + seekToUrl
        val timelineXml = """
            <MediaContainer commandID="1">
              <Timeline type="video" state="playing" volume="75" time="900000" duration="5400000" key="/library/metadata/555" address="192.168.1.70" port="32400"/>
            </MediaContainer>
        """.trimIndent()
        val plexTl = PlexProto.parseTimeline(timelineXml)
        assertNotNull(plexTl)
        assertTrue(plexTl!!.isActivePlayback)
        assertEquals(900_000L, plexTl.timeMs)
        assertEquals(5_400_000L, plexTl.durationMs)
        assertEquals("555", plexTl.ratingKey)
        assertEquals("192.168.1.70", plexTl.serverAddress)
        assertEquals(32400, plexTl.serverPort)

        val playerEp = PlexProto.parseEndpoint("192.168.1.227:32500")!!
        val plexSeek = PlexProto.seekToUrl(playerEp, 900_000L, "video", commandId = 7)
        assertEquals("http://192.168.1.227:32500/player/playback/seekTo?commandID=7&offset=900000&type=video", plexSeek)
    }

    @Test
    fun subtitleAndAudioTracksParseAndBuildCommandsAcrossKodiJellyfinAndPlex() {
        // 0. Language & channel formatters
        assertEquals("English", MediaTrackFormat.languageName("eng"))
        assertEquals("French", MediaTrackFormat.languageName("fra"))
        assertEquals("Japanese", MediaTrackFormat.languageName("jpn"))
        assertEquals("7.1", MediaTrackFormat.channelLayout(8))
        assertEquals("5.1", MediaTrackFormat.channelLayout(6))

        // 1. Kodi JSON-RPC tracks parse + SetSubtitle / SetAudioStream payloads
        val kodiProps = """
            {
              "jsonrpc": "2.0",
              "id": 1,
              "result": {
                "subtitleenabled": true,
                "currentsubtitle": {"index": 1, "language": "eng", "name": "SDH"},
                "subtitles": [
                  {"index": 0, "language": "eng", "name": "English", "isdefault": true, "isforced": false, "isimpaired": false},
                  {"index": 1, "language": "eng", "name": "SDH", "isdefault": false, "isforced": false, "isimpaired": true},
                  {"index": 2, "language": "fre", "name": "Forced", "isdefault": false, "isforced": true, "isimpaired": false}
                ],
                "currentaudiostream": {"index": 0, "language": "eng"},
                "audiostreams": [
                  {"index": 0, "language": "eng", "name": "TrueHD Atmos", "codec": "truehd", "channels": 8, "isdefault": true},
                  {"index": 1, "language": "jpn", "name": "", "codec": "dts", "channels": 6, "isdefault": false}
                ]
              }
            }
        """.trimIndent()
        val kodiTracks = KodiProto.parsePlayerTracks(kodiProps, playerId = 1, mediaTitle = "Dune: Part Two")
        assertNotNull(kodiTracks)
        assertEquals("Dune: Part Two", kodiTracks!!.mediaTitle)
        assertTrue(kodiTracks.subtitlesEnabled)
        assertEquals("1", kodiTracks.activeSubtitleId)
        assertEquals(3, kodiTracks.subtitles.size)
        assertTrue(kodiTracks.subtitles[1].isActive && kodiTracks.subtitles[1].isHearingImpaired)
        assertTrue(kodiTracks.subtitles[2].isForced && kodiTracks.subtitles[2].title == "French")
        assertEquals(2, kodiTracks.audioTracks.size)
        assertTrue(kodiTracks.audioTracks[0].isActive && kodiTracks.audioTracks[0].detail.contains("7.1"))
        assertEquals("Japanese", kodiTracks.audioTracks[1].title)

        val setSubOn = KodiProto.playerSetSubtitleJson(1, 2)
        assertTrue(setSubOn.contains("\"Player.SetSubtitle\"") && setSubOn.contains("\"subtitle\":2") && setSubOn.contains("\"enable\":true"))
        val setSubOff = KodiProto.playerSetSubtitleJson(1, null)
        assertTrue(setSubOff.contains("\"subtitle\":\"off\"") && setSubOff.contains("\"enable\":false"))
        val setAudio = KodiProto.playerSetAudioStreamJson(1, 1)
        assertTrue(setAudio.contains("\"Player.SetAudioStream\"") && setAudio.contains("\"stream\":1"))

        // 2. Jellyfin /Sessions MediaStreams parsing
        val jfSessionsJson = """
            [
              {
                "Id": "sess9",
                "DeviceName": "Living Room TV",
                "Client": "Android TV",
                "UserName": "Alex",
                "SupportsRemoteControl": true,
                "PlayState": {
                  "PositionTicks": 600000000,
                  "IsPaused": false,
                  "SubtitleStreamIndex": 3,
                  "AudioStreamIndex": 1
                },
                "NowPlayingItem": {
                  "Id": "item9",
                  "Name": "Interstellar",
                  "Type": "Movie",
                  "RunTimeTicks": 100000000000,
                  "MediaStreams": [
                    {"Index": 0, "Type": "Video", "Codec": "hevc"},
                    {"Index": 1, "Type": "Audio", "Language": "eng", "Codec": "truehd", "ChannelLayout": "7.1", "DisplayTitle": "English TrueHD 7.1", "IsDefault": true},
                    {"Index": 2, "Type": "Subtitle", "Language": "eng", "Codec": "srt", "DisplayTitle": "English (SRT)"},
                    {"Index": 3, "Type": "Subtitle", "Language": "spa", "Codec": "ass", "DisplayTitle": "Spanish (Forced)", "IsForced": true}
                  ]
                }
              }
            ]
        """.trimIndent()
        val jfTracks = JellyfinProto.parseSessions(jfSessionsJson).single().tracks
        assertNotNull(jfTracks)
        assertEquals("Interstellar", jfTracks!!.mediaTitle)
        assertTrue(jfTracks.subtitlesEnabled)
        assertEquals("3", jfTracks.activeSubtitleId)
        assertEquals("1", jfTracks.activeAudioId)
        assertEquals(2, jfTracks.subtitles.size)
        assertTrue(jfTracks.subtitles[1].isActive && jfTracks.subtitles[1].isForced)
        assertEquals(1, jfTracks.audioTracks.size)
        assertTrue(jfTracks.audioTracks[0].isActive)

        // 3. Plex timeline stream IDs + PMS metadata Stream parsing + setStreams/part URLs
        val plexTlXml = """
            <MediaContainer commandID="1">
              <Timeline type="video" state="playing" time="1000" duration="60000" key="/library/metadata/42" subtitleStreamID="202" audioStreamID="101" address="192.168.1.70" port="32400"/>
            </MediaContainer>
        """.trimIndent()
        val plexTl = PlexProto.parseTimeline(plexTlXml)
        assertNotNull(plexTl)
        assertEquals("202", plexTl!!.subtitleStreamId)
        assertEquals("101", plexTl.audioStreamId)

        val plexMetaJson = """
            {
              "MediaContainer": {
                "Metadata": [
                  {
                    "ratingKey": "42",
                    "title": "Severance",
                    "Media": [
                      {
                        "Part": [
                          {
                            "id": 999,
                            "Stream": [
                              {"id": 100, "streamType": 1, "codec": "hevc"},
                              {"id": 101, "streamType": 2, "selected": true, "codec": "eac3", "channels": 6, "language": "English", "displayTitle": "English (EAC3 5.1)"},
                              {"id": 201, "streamType": 3, "selected": true, "codec": "srt", "language": "English", "displayTitle": "English (SRT)"},
                              {"id": 202, "streamType": 3, "codec": "srt", "language": "French", "displayTitle": "French (Forced)", "forced": true}
                            ]
                          }
                        ]
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val plexTracks = PlexProto.parseMediaTracks(plexMetaJson, plexTl, "192.168.1.70:32400")
        assertNotNull(plexTracks)
        assertEquals("999", plexTracks!!.plexPartId)
        assertEquals("202", plexTracks.activeSubtitleId)
        assertTrue(plexTracks.subtitles[1].isActive && plexTracks.subtitles[1].isForced)
        assertFalse(plexTracks.subtitles[0].isActive)
        assertEquals("101", plexTracks.activeAudioId)

        val plexOffTracks = PlexProto.parseMediaTracks(plexMetaJson, plexTl.copy(subtitleStreamId = "0"))
        assertFalse(plexOffTracks!!.subtitlesEnabled)
        assertEquals(null, plexOffTracks.activeSubtitleId)

        val playerEp2 = PlexProto.parseEndpoint("192.168.1.227:32500")!!
        val serverEp2 = PlexProto.parseServerEndpoint("192.168.1.70:32400")!!
        assertEquals(
            "http://192.168.1.227:32500/player/playback/setStreams?commandID=9&subtitleStreamID=202&type=video",
            PlexProto.setStreamsUrl(playerEp2, subtitleStreamId = "202", commandId = 9),
        )
        assertEquals(
            "http://192.168.1.70:32400/library/parts/999?subtitleStreamID=0&allParts=1",
            PlexProto.serverPartStreamsUrl(serverEp2, partId = "999", subtitleStreamId = "0"),
        )
    }

    @Test
    fun libraryShortcutsAndExpandedPlaybackHelpersWorkAcrossAllThree() {
        // 1. Pinned Library Shortcuts parsing & resolution (exact ID + semantic kind fallback)
        val defaults = MediaLibraryShortcuts.defaultShortcuts()
        assertEquals(4, defaults.size)
        assertEquals("recent", MediaLibraryShortcuts.parseSectionId(defaults[0].id))
        assertEquals("movies", MediaLibraryShortcuts.parseSectionId(defaults[1].id))
        assertEquals(null, MediaLibraryShortcuts.parseSectionId("com.netflix.ninja"))

        val plexSections = listOf(
            MediaLibrarySection("recent", "Recent", MediaSectionKind.RECENT),
            MediaLibrarySection("1", "4K Movies", MediaSectionKind.MOVIES),
            MediaLibrarySection("2", "Anime & Shows", MediaSectionKind.SHOWS),
            MediaLibrarySection("3", "FLAC Music", MediaSectionKind.MUSIC),
        )
        assertEquals("1", MediaLibraryShortcuts.resolveSectionId(plexSections, "movies"))
        assertEquals("2", MediaLibraryShortcuts.resolveSectionId(plexSections, "shows"))
        assertEquals("3", MediaLibraryShortcuts.resolveSectionId(plexSections, "3"))
        assertEquals("recent", MediaLibraryShortcuts.resolveSectionId(plexSections, "nonexistent"))

        val mapped = MediaLibraryShortcuts.fromSections(plexSections)
        assertEquals("media_lib:1", mapped[1].id)
        assertEquals("4K Movies", mapped[1].title)

        // 2. Kodi repeat/shuffle JSON-RPC payloads
        val kodiRep = KodiProto.playerSetRepeatJson(1, "cycle")
        assertTrue(kodiRep.contains("\"Player.SetRepeat\"") && kodiRep.contains("\"repeat\":\"cycle\""))
        val kodiShuf = KodiProto.playerSetShuffleJson(1, "toggle")
        assertTrue(kodiShuf.contains("\"Player.SetShuffle\"") && kodiShuf.contains("\"shuffle\":\"toggle\""))

        // 3. Plex repeat/shuffle setParameters URLs
        val playerEp = PlexProto.parseEndpoint("192.168.1.227:32500")!!
        assertEquals(
            "http://192.168.1.227:32500/player/playback/setParameters?commandID=12&repeat=2&type=video",
            PlexProto.setPlaybackParameterUrl(playerEp, "repeat", 2, "video", commandId = 12),
        )
        assertEquals(
            "http://192.168.1.227:32500/player/playback/setParameters?commandID=13&shuffle=1&type=music",
            PlexProto.setPlaybackParameterUrl(playerEp, "shuffle", 1, "music", commandId = 13),
        )

        // 4. Kodi JSON-RPC 2.0 batching for ±1s subtitle/audio sync + Now Playing plot/year/rating/genres
        val singleAct = KodiProto.executeActionBatchJson("subtitledelayplus", 1)
        assertTrue(singleAct.trim().startsWith("{"))
        val batchAct = KodiProto.executeActionBatchJson("subtitledelayplus", 10)
        val batchArr = org.json.JSONArray(batchAct)
        assertEquals(10, batchArr.length())
        assertEquals("subtitledelayplus", batchArr.getJSONObject(9).getJSONObject("params").getString("action"))

        val kodiProps = """{"jsonrpc":"2.0","id":1,"result":{"time":{"hours":0,"minutes":10,"seconds":0,"milliseconds":0},"totaltime":{"hours":2,"minutes":46,"seconds":0,"milliseconds":0},"speed":1,"canseek":true}}"""
        val kodiItem = """{"jsonrpc":"2.0","id":1,"result":{"item":{"title":"Dune: Part Two","plot":"Paul unites with the Fremen.","year":2024,"rating":8.5,"runtime":9960,"genre":["Sci-Fi","Adventure"]}}}"""
        val kodiNp = KodiProto.parseNowPlaying(kodiProps, kodiItem, playerId = 1)
        assertNotNull(kodiNp)
        assertTrue(kodiNp!!.hasDetails)
        assertEquals("Paul unites with the Fremen.", kodiNp.overview)
        assertEquals(2024, kodiNp.year)
        assertEquals(166, kodiNp.runtimeMinutes)
        assertEquals("8.5", kodiNp.rating)
        assertEquals("Sci-Fi · Adventure", kodiNp.genres)
    }

    @Test
    fun kodiJsonRpcBatchBuildersAndParsers() {
        // 1. Poll status batch (volume/muted + active players in one HTTP request)
        val pollReq = org.json.JSONArray(KodiProto.pollStatusBatchJson())
        assertEquals(2, pollReq.length())
        assertEquals("Application.GetProperties", pollReq.getJSONObject(0).getString("method"))
        assertEquals("Player.GetActivePlayers", pollReq.getJSONObject(1).getString("method"))

        // Out-of-order response IDs still map cleanly (idle state)
        val idleResp = """
            [
              {"jsonrpc":"2.0","id":2,"result":[]},
              {"jsonrpc":"2.0","id":1,"result":{"volume":62,"muted":false}}
            ]
        """.trimIndent()
        val idleParsed = KodiProto.parsePollStatusBatch(idleResp)
        assertNotNull(idleParsed)
        assertEquals(62, idleParsed!!.audio?.volume)
        assertEquals(false, idleParsed.audio?.muted)
        assertEquals(null, idleParsed.activePlayerId)

        // Playing state
        val playingResp = """
            [
              {"jsonrpc":"2.0","id":1,"result":{"volume":80,"muted":true}},
              {"jsonrpc":"2.0","id":2,"result":[{"playerid":1,"type":"video"}]}
            ]
        """.trimIndent()
        val playingParsed = KodiProto.parsePollStatusBatch(playingResp)
        assertNotNull(playingParsed)
        assertEquals(80, playingParsed!!.audio?.volume)
        assertEquals(true, playingParsed.audio?.muted)
        assertEquals(1, playingParsed.activePlayerId)

        // Invalid / non-batch payload returns null
        assertEquals(null, KodiProto.parsePollStatusBatch("""{"error":"nope"}"""))

        // 2. Now Playing batch (Player.GetProperties + Player.GetItem in one request)
        val npReq = org.json.JSONArray(KodiProto.nowPlayingBatchJson(1))
        assertEquals(2, npReq.length())
        assertEquals("Player.GetProperties", npReq.getJSONObject(0).getString("method"))
        assertEquals("Player.GetItem", npReq.getJSONObject(1).getString("method"))

        val npResp = """
            [
              {"jsonrpc":"2.0","id":2,"result":{"item":{"title":"Arrival","year":2016,"plot":"Linguist meets aliens.","rating":7.9,"genre":["Sci-Fi"]}}},
              {"jsonrpc":"2.0","id":1,"result":{"time":{"hours":0,"minutes":20,"seconds":0,"milliseconds":0},"totaltime":{"hours":1,"minutes":56,"seconds":0,"milliseconds":0},"speed":1,"canseek":true}}
            ]
        """.trimIndent()
        val np = KodiProto.parseNowPlayingBatch(npResp, playerId = 1)
        assertNotNull(np)
        assertEquals("Arrival", np!!.title)
        assertEquals(2016, np.year)
        assertTrue(np.playing)
        assertEquals(20 * 60_000L, np.positionMs)

        // 3. Tracks batch (subtitles/audio + title in one request)
        val tracksReq = org.json.JSONArray(KodiProto.tracksBatchJson(1))
        assertEquals(2, tracksReq.length())
        val tracksResp = """
            [
              {"jsonrpc":"2.0","id":1,"result":{"subtitleenabled":true,"currentsubtitle":{"index":0},"subtitles":[{"index":0,"language":"eng","name":"English"}],"currentaudiostream":{"index":0},"audiostreams":[{"index":0,"language":"eng","codec":"eac3","channels":6}]}},
              {"jsonrpc":"2.0","id":2,"result":{"item":{"title":"Arrival"}}}
            ]
        """.trimIndent()
        val tracks = KodiProto.parseTracksBatch(tracksResp, playerId = 1)
        assertNotNull(tracks)
        assertEquals("Arrival", tracks!!.mediaTitle)
        assertEquals(1, tracks.subtitles.size)
        assertEquals(1, tracks.audioTracks.size)

        // 4. Recent library batch & add-ons batch
        val recentReq = org.json.JSONArray(KodiProto.recentLibraryBatchJson(15))
        assertEquals(2, recentReq.length())
        assertEquals("VideoLibrary.GetRecentlyAddedMovies", recentReq.getJSONObject(0).getString("method"))
        assertEquals("VideoLibrary.GetRecentlyAddedEpisodes", recentReq.getJSONObject(1).getString("method"))

        val addonsReq = org.json.JSONArray(KodiProto.addonsBatchJson(listOf("xbmc.addon.video", "xbmc.addon.audio", "xbmc.addon.executable")))
        assertEquals(3, addonsReq.length())
        assertEquals("xbmc.addon.executable", addonsReq.getJSONObject(2).getJSONObject("params").getString("type"))
    }

    @Test
    fun stabilityEdgeCases_malformedLocalesNullVolumePlayerPriorityAndPlexIpv6() {
        // 1. Malformed 2-char language tags must never throw IllformedLocaleException
        assertEquals("??", MediaTrackFormat.languageName("??"))
        assertEquals("01", MediaTrackFormat.languageName("01"))
        assertEquals("--", MediaTrackFormat.languageName("--"))
        assertEquals("English", MediaTrackFormat.languageName("en"))

        // 2. Kodi JSON null volume must return null (not 0%)
        assertEquals(
            null,
            KodiProto.parseAudioState("""{"jsonrpc":"2.0","id":1,"result":{"volume":null,"muted":false}}"""),
        )

        // 3. Kodi active player priority prefers video/audio over picture slideshows
        assertEquals(
            1,
            KodiProto.parseActivePlayerId(
                """{"jsonrpc":"2.0","id":1,"result":[{"playerid":2,"type":"picture"},{"playerid":1,"type":"video"}]}""",
            ),
        )
        assertEquals(
            0,
            KodiProto.parseActivePlayerId(
                """{"jsonrpc":"2.0","id":1,"result":[{"playerid":2,"type":"picture"},{"playerid":0,"type":"audio"}]}""",
            ),
        )

        // 4. Plex IPv6, case-insensitive scheme, and query/fragment stripping
        val v6WithPort = PlexProto.parseServerEndpoint("HTTP://[fd00::1]:32400/library?x=1#top")
        assertNotNull(v6WithPort)
        assertEquals("fd00::1", v6WithPort!!.host)
        assertEquals(32400, v6WithPort.port)
        assertEquals("http://[fd00::1]:32400/identity", PlexProto.serverIdentityUrl(v6WithPort))

        val v6Bare = PlexProto.parseServerEndpoint("fd00::1")
        assertNotNull(v6Bare)
        assertEquals("fd00::1", v6Bare!!.host)
        assertEquals(32400, v6Bare.port)

        val v6Bracketed = PlexProto.parseEndpoint("[fd00::1]")
        assertNotNull(v6Bracketed)
        assertEquals("fd00::1", v6Bracketed!!.host)
        assertEquals(32500, v6Bracketed.port)
    }
}
